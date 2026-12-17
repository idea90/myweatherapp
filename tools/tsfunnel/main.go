// tsfunnel joins the user's tailnet as its own device (using Tailscale's tsnet
// library, no VPN needed) and publishes the local Phone MCP server on the
// internet with Tailscale Funnel: https://<hostname>.<tailnet>.ts.net
//
// TLS is terminated here, on the phone, with a certificate Tailscale obtains for
// the device; Funnel relays the encrypted connection.
//
// It talks to the app with one-line messages on stdout:
//
//	PHONEMCP_STATE <backend state>   e.g. NeedsLogin, Starting, Running
//	PHONEMCP_LOGIN <url>             open this to log the device in
//	PHONEMCP_ENABLE <url>            open this to turn on HTTPS + Funnel for the tailnet (one click)
//	PHONEMCP_URL <https url>         public base URL, ready for requests
//	PHONEMCP_ERROR <message>         fatal; the process exits after printing it
//
// It exits when stdin closes, so it can't outlive the app (it may run as root).
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"strings"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/envknob"
	"tailscale.com/net/netns"
	"tailscale.com/tailcfg/nodecap"
	"tailscale.com/tsnet"
)

func emit(kind, msg string) {
	fmt.Printf("PHONEMCP_%s %s\n", kind, strings.ReplaceAll(msg, "\n", " "))
}

func fatal(msg string) {
	emit("ERROR", msg)
	os.Exit(1)
}

func main() {
	dir := flag.String("dir", "", "state directory (keeps the login between runs)")
	hostname := flag.String("hostname", "phone-mcp", "device name in the tailnet; becomes the first part of the URL")
	target := flag.String("target", "", "local server to publish, e.g. http://127.0.0.1:34007")
	localTest := flag.String("local-test", "", "testing only: serve the proxy on this plain-HTTP address instead of Funnel")
	verbose := flag.Bool("v", false, "print tailscale's own logs to stderr")
	flag.Parse()

	targetURL, err := url.Parse(*target)
	if err != nil || targetURL.Scheme != "http" || targetURL.Host == "" {
		fatal("-target must be http://127.0.0.1:<port>")
	}
	proxy := httputil.NewSingleHostReverseProxy(targetURL)
	proxy.FlushInterval = -1 // pass responses through immediately
	proxy.ErrorHandler = func(w http.ResponseWriter, r *http.Request, err error) {
		http.Error(w, "Phone MCP server is not reachable", http.StatusBadGateway)
	}
	handler := http.Handler(proxy)

	// Exit as soon as the app closes our stdin (app stopped, crashed or was killed).
	go func() {
		_, _ = io.Copy(io.Discard, os.Stdin)
		os.Exit(0)
	}()

	if *localTest != "" {
		ln, err := net.Listen("tcp", *localTest)
		if err != nil {
			fatal(err.Error())
		}
		emit("URL", "http://"+ln.Addr().String())
		fatal(http.Serve(ln, handler).Error())
	}

	if *dir == "" {
		fatal("-dir is required")
	}
	// tsnet runs in userspace with no TUN device, so there is no need to steer its
	// own sockets around one (that needs SO_MARK, which plain app processes lack).
	netns.SetEnabled(false)
	// Don't upload logs to Tailscale (log.tailscale.com).
	envknob.SetNoLogsNoSupport()

	srv := &tsnet.Server{
		Dir:      *dir,
		Hostname: *hostname,
		Logf:     func(string, ...any) {},
		UserLogf: func(format string, args ...any) { log.Printf(format, args...) },
	}
	if *verbose {
		srv.Logf = log.Printf
	}
	log.SetOutput(os.Stderr)

	lc, err := srv.LocalClient() // starts the node
	if err != nil {
		fatal("starting Tailscale: " + err.Error())
	}
	ready := make(chan struct{})
	go reportLogin(lc, ready)

	// Wait until the device is logged in.
	if _, err := srv.Up(context.Background()); err != nil {
		fatal("Tailscale: " + err.Error())
	}
	close(ready)
	emit("STATE", "Running")

	// Same flow as `tailscale funnel`: if HTTPS/Funnel aren't allowed yet, Tailscale gives a link
	// to a page that turns them on, then we wait for the permission to arrive.
	if err := enableFunnel(lc); err != nil {
		fatal(explain(err))
	}

	ln, err := srv.ListenFunnel("tcp", ":443", tsnet.FunnelOnly())
	if err != nil {
		fatal(explain(err))
	}

	domains := srv.CertDomains()
	if len(domains) == 0 {
		fatal("HTTPS certificates are off for this tailnet. Turn on HTTPS in the Tailscale admin console (DNS page).")
	}
	domain := domains[0]

	// Fetch the TLS certificate now, so the first request from Claude isn't the one that waits for it.
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	if _, _, err := lc.CertPair(ctx, domain); err != nil {
		log.Printf("certificate not ready yet (will retry on first request): %v", err)
	}
	cancel()

	emit("URL", "https://"+domain)
	server := &http.Server{
		Handler:           handler,
		ReadHeaderTimeout: 30 * time.Second,
		IdleTimeout:       2 * time.Minute,
	}
	err = server.Serve(ln)
	if !errors.Is(err, http.ErrServerClosed) {
		fatal("serving: " + err.Error())
	}
}

// enableFunnel makes sure this device may use HTTPS certificates and Funnel. When it may not,
// it prints the enable link from Tailscale and waits (up to 30 minutes) for the user to click it.
func enableFunnel(lc *local.Client) error {
	hasCaps := func() (bool, error) {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		st, err := lc.StatusWithoutPeers(ctx)
		if err != nil {
			return false, err
		}
		return st.Self != nil && st.Self.HasCap(nodecap.HTTPS) && st.Self.HasCap(nodecap.Funnel), nil
	}
	if ok, err := hasCaps(); err != nil || ok {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	info, err := lc.QueryFeature(ctx, "funnel")
	cancel()
	if err != nil {
		return fmt.Errorf("asking Tailscale how to enable Funnel: %w", err)
	}
	if info.Complete {
		return nil
	}
	if info.URL == "" {
		// No link for this user (e.g. not an admin of the tailnet).
		msg := strings.TrimSpace(info.Text)
		if msg == "" {
			msg = "Funnel isn't enabled for this tailnet, and Tailscale gave no link to enable it. Ask the tailnet admin to enable it."
		}
		return errors.New(msg)
	}
	emit("ENABLE", info.URL)
	deadline := time.Now().Add(30 * time.Minute)
	for time.Now().Before(deadline) {
		time.Sleep(2 * time.Second)
		if ok, err := hasCaps(); err == nil && ok {
			emit("STATE", "FunnelEnabled")
			return nil
		}
	}
	return errors.New("timed out waiting for Funnel to be enabled")
}

// reportLogin prints the backend state and, when needed, the login URL until the node is up.
func reportLogin(lc *local.Client, ready <-chan struct{}) {
	var lastState, lastURL string
	for {
		select {
		case <-ready:
			return
		default:
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		st, err := lc.StatusWithoutPeers(ctx)
		cancel()
		if err == nil {
			if st.BackendState != lastState {
				lastState = st.BackendState
				emit("STATE", lastState)
			}
			if st.AuthURL != "" && st.AuthURL != lastURL {
				lastURL = st.AuthURL
				emit("LOGIN", lastURL)
			}
		}
		time.Sleep(time.Second)
	}
}

// explain turns Funnel setup errors into steps the user can take.
func explain(err error) string {
	msg := err.Error()
	switch {
	case strings.Contains(msg, "HTTPS must be enabled"):
		return "Turn on HTTPS certificates in the Tailscale admin console (DNS page), then start again."
	case strings.Contains(strings.ToLower(msg), "funnel"):
		return "Funnel isn't allowed for this device yet. In the Tailscale admin console, enable Funnel (it adds a 'funnel' node attribute to your access policy), then start again. (" + msg + ")"
	default:
		return msg
	}
}
