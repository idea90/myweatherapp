package main

// Added for Phone MCP (same file as tools/cloudflared/zz_android_dns.go). Static linux/arm64 Go binaries on Android cannot resolve
// DNS: there is no /etc/resolv.conf, so Go falls back to 127.0.0.1:53 and [::1]:53.
// This sends every lookup to the servers in CLOUDFLARED_DNS (comma separated
// host:port), trying each in turn, and is a no-op when the variable is unset.
//
// It changes net.DefaultResolver IN PLACE instead of replacing the pointer:
// cloudflared packages capture method values such as net.DefaultResolver.LookupSRV
// in package-level variables, which are initialised before this init() runs, so a
// new *net.Resolver would never be seen by them.

import (
	"context"
	"net"
	"os"
	"strings"
	"sync/atomic"
	"time"
)

func init() {
	raw := strings.TrimSpace(os.Getenv("CLOUDFLARED_DNS"))
	if raw == "" {
		return
	}
	var servers []string
	for _, s := range strings.Split(raw, ",") {
		if s = strings.TrimSpace(s); s != "" {
			if _, _, err := net.SplitHostPort(s); err != nil {
				s = net.JoinHostPort(s, "53")
			}
			servers = append(servers, s)
		}
	}
	if len(servers) == 0 {
		return
	}
	// UDP "connects" never fail, so trying servers in a loop would always pick the
	// first one. Instead each dial (Go's resolver dials once per attempt) takes the
	// next server, so a dead server only costs one attempt.
	var next atomic.Uint32
	net.DefaultResolver.PreferGo = true
	net.DefaultResolver.Dial = func(ctx context.Context, network, _ string) (net.Conn, error) {
		d := net.Dialer{Timeout: 4 * time.Second}
		start := int(next.Add(1)-1) % len(servers)
		var lastErr error
		for i := range servers {
			c, err := d.DialContext(ctx, network, servers[(start+i)%len(servers)])
			if err == nil {
				return c, nil
			}
			lastErr = err
		}
		return nil, lastErr
	}
}
