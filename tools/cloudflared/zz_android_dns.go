package main

// Added for Phone MCP. Static linux/arm64 Go binaries on Android cannot resolve
// DNS: there is no /etc/resolv.conf, so Go falls back to 127.0.0.1:53. This
// sends every lookup to the servers in CLOUDFLARED_DNS (comma separated host:port),
// trying each in turn, and is a no-op when the variable is unset.

import (
	"context"
	"net"
	"os"
	"strings"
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
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			d := net.Dialer{Timeout: 4 * time.Second}
			var lastErr error
			for _, s := range servers {
				c, err := d.DialContext(ctx, network, s)
				if err == nil {
					return c, nil
				}
				lastErr = err
			}
			return nil, lastErr
		},
	}
}
