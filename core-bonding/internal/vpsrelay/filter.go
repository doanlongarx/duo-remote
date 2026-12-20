package vpsrelay

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net/netip"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
)

var (
	ErrPacketMalformed = errors.New("vpsrelay: malformed IP packet")
	ErrIPv6Blocked     = errors.New("vpsrelay: IPv6 packet blocked to prevent leak")
	ErrSSRFBlocked     = errors.New("vpsrelay: destination IP blocked by anti-SSRF policy")
)

// ValidateDecryptedPacket inspects a decrypted raw IP packet arriving from a Host
// before forwarding it to the VPS TUN / Internet.
//
// Enforces:
//   - Valid IPv4 header (blocks IPv6 and unknown IP versions)
//   - Hard Anti-SSRF blocklist on destination IP: loopback (127.0.0.0/8),
//     cloud metadata & link-local (169.254.0.0/16 including 169.254.169.254),
//     RFC1918 private (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16),
//     CGNAT (100.64.0.0/10), multicast (224.0.0.0/4), reserved/broadcast (240.0.0.0/4),
//     and unspecified (0.0.0.0/8).
//   - Rejects multicast/broadcast/loopback/unspecified source IP spoofing (while permitting
//     the virtual TUN source IP such as 10.251.0.x).
func ValidateDecryptedPacket(pkt []byte) error {
	if len(pkt) < 20 {
		return fmt.Errorf("%w: length %d < 20", ErrPacketMalformed, len(pkt))
	}
	ver := pkt[0] >> 4
	if ver == 6 {
		return ErrIPv6Blocked
	}
	if ver != 4 {
		return fmt.Errorf("%w: unsupported IP version %d", ErrPacketMalformed, ver)
	}

	ihl := int(pkt[0]&0x0F) * 4
	if ihl < 20 || ihl > len(pkt) {
		return fmt.Errorf("%w: invalid IHL %d for len %d", ErrPacketMalformed, ihl, len(pkt))
	}
	totalLen := int(binary.BigEndian.Uint16(pkt[2:4]))
	if totalLen < ihl || totalLen > len(pkt) {
		return fmt.Errorf("%w: invalid totalLen %d (ihl=%d, len=%d)", ErrPacketMalformed, totalLen, ihl, len(pkt))
	}

	src := netip.AddrFrom4([4]byte{pkt[12], pkt[13], pkt[14], pkt[15]})
	if src.IsUnspecified() || src.IsLoopback() || src.IsMulticast() || src.IsLinkLocalUnicast() || src == netip.AddrFrom4([4]byte{255, 255, 255, 255}) {
		return fmt.Errorf("%w: invalid source IP %s", ErrPacketMalformed, src)
	}

	dst := netip.AddrFrom4([4]byte{pkt[16], pkt[17], pkt[18], pkt[19]})
	if socks.IsBlockedAddr(dst) {
		return fmt.Errorf("%w: %s", ErrSSRFBlocked, dst)
	}
	return nil
}
