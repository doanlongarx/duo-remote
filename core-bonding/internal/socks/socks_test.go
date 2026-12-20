package socks

import (
	"context"
	"errors"
	"net"
	"testing"
)

func TestAntiSSRFBlocklist(t *testing.T) {
	blocked := []string{
		"127.0.0.1",
		"127.0.55.1",
		"0.0.0.0",
		"10.0.0.1",
		"10.255.255.254",
		"172.16.0.1",
		"172.31.255.254",
		"192.168.0.1",
		"192.168.1.212",
		"169.254.169.254",
		"100.64.0.1",
		"224.0.0.1",
		"239.255.255.250",
		"255.255.255.255",
		"::1",
		"::",
		"fe80::1",
		"fc00::1",
		"fd12:3456::1",
		"ff02::1",
		"::ffff:127.0.0.1",
		"::ffff:192.168.1.1",
	}
	for _, s := range blocked {
		ip := net.ParseIP(s)
		if err := ValidateIP(ip); !errors.Is(err, ErrSSRFBlocked) {
			t.Errorf("expected SSRF block for %s, got err=%v", s, err)
		}
	}

	allowed := []string{
		"1.1.1.1",
		"8.8.8.8",
		"93.184.216.34",
		"172.32.0.1",
		"2606:4700:4700::1111",
	}
	for _, s := range allowed {
		ip := net.ParseIP(s)
		if err := ValidateIP(ip); err != nil {
			t.Errorf("expected public IP %s allowed, got err=%v", s, err)
		}
	}
}

func TestSocks5RejectsLoopbackAndLANTargets(t *testing.T) {
	srv := NewServer() // Default production Anti-SSRF policy

	targets := []struct {
		name string
		host string
		port uint16
	}{
		{"loopback_v4", "127.0.0.1", 19840},
		{"lan_192_168", "192.168.1.1", 80},
		{"lan_10", "10.0.0.1", 443},
		{"lan_172_16", "172.16.0.10", 8080},
		{"link_local_metadata", "169.254.169.254", 80},
		{"multicast", "224.0.0.251", 5353},
		{"loopback_v6", "::1", 80},
	}

	for _, tc := range targets {
		t.Run(tc.name, func(t *testing.T) {
			cConn, sConn := net.Pipe()
			errCh := make(chan error, 1)
			go func() {
				errCh <- srv.ServeStream(context.Background(), sConn)
			}()

			_, err := ClientConnect(cConn, tc.host, tc.port)
			var repErr *ReplyError
			if !errors.As(err, &repErr) || repErr.Code != RepNotAllowed {
				t.Fatalf("expected SOCKS5 RepNotAllowed (0x02) for %s, got %v", tc.host, err)
			}
			srvErr := <-errCh
			if !errors.Is(srvErr, ErrSSRFBlocked) {
				t.Fatalf("expected server ErrSSRFBlocked for %s, got %v", tc.host, srvErr)
			}
		})
	}
}
