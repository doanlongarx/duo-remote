package socks

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
)

var (
	ErrSSRFBlocked = errors.New("socks: destination blocked by anti-SSRF policy")

	blockedPrefixes = mustParsePrefixes([]string{
		"0.0.0.0/8",          // RFC 1122 "this network" / unspecified
		"10.0.0.0/8",         // RFC 1918 private
		"100.64.0.0/10",      // RFC 6598 CGNAT / shared address space
		"127.0.0.0/8",        // Loopback
		"169.254.0.0/16",     // Link-local / cloud metadata (169.254.169.254)
		"172.16.0.0/12",      // RFC 1918 private
		"192.0.0.0/24",       // IETF protocol assignments
		"192.0.2.0/24",       // TEST-NET-1
		"192.168.0.0/16",     // RFC 1918 private
		"198.18.0.0/15",      // Benchmarking
		"198.51.100.0/24",    // TEST-NET-2
		"203.0.113.0/24",     // TEST-NET-3
		"224.0.0.0/4",        // Multicast
		"240.0.0.0/4",        // Reserved / broadcast 255.255.255.255/32
		"::/128",             // IPv6 unspecified
		"::1/128",            // IPv6 loopback
		"fc00::/7",           // IPv6 Unique Local Address (ULA)
		"fe80::/10",          // IPv6 link-local
		"ff00::/8",           // IPv6 multicast
	})
)

func mustParsePrefixes(list []string) []netip.Prefix {
	out := make([]netip.Prefix, 0, len(list))
	for _, s := range list {
		out = append(out, netip.MustParsePrefix(s))
	}
	return out
}

// IsBlockedAddr returns true if addr falls into loopback, RFC1918 private,
// link-local, multicast, unspecified, CGNAT, or IPv6 ULA ranges.
// IPv4-mapped IPv6 addresses (e.g. ::ffff:127.0.0.1) are unmapped before checking.
func IsBlockedAddr(addr netip.Addr) bool {
	if !addr.IsValid() {
		return true
	}
	a := addr.Unmap()
	if a.IsLoopback() || a.IsPrivate() || a.IsLinkLocalUnicast() ||
		a.IsLinkLocalMulticast() || a.IsMulticast() || a.IsUnspecified() ||
		a.IsInterfaceLocalMulticast() {
		return true
	}
	for _, p := range blockedPrefixes {
		if p.Contains(a) {
			return true
		}
	}
	return false
}

// ValidateIP returns ErrSSRFBlocked if ip is not a globally routable unicast address.
func ValidateIP(ip net.IP) error {
	if ip == nil {
		return ErrSSRFBlocked
	}
	addr, ok := netip.AddrFromSlice(ip)
	if !ok {
		return ErrSSRFBlocked
	}
	if IsBlockedAddr(addr) {
		return fmt.Errorf("%w: %s", ErrSSRFBlocked, addr.Unmap().String())
	}
	return nil
}

// Policy controls outbound destination filtering on the Worker SOCKS5 engine.
// Production builds ALWAYS use DefaultPolicy() which blocks all private/loopback/link-local/multicast IPs.
type Policy struct {
	CheckIP func(ip net.IP) error
}

// DefaultPolicy enforces full Anti-SSRF protection.
func DefaultPolicy() Policy {
	return Policy{CheckIP: ValidateIP}
}

func (p Policy) check(ip net.IP) error {
	if p.CheckIP != nil {
		return p.CheckIP(ip)
	}
	return ValidateIP(ip)
}
