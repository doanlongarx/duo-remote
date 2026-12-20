package packetengine

import (
	"encoding/binary"
	"net"
)

const (
	MinTUNMTU     = 1350
	MaxTUNMTU     = 1400
	DefaultTUNMTU = 1380

	// Extra encapsulation margin for Worker multiplexed AEAD tunnel leg.
	WorkerTunnelOverhead = 40
)

// NormalizeMTU clamps TUN MTU cleanly into [1350, 1400] bytes (default 1380).
func NormalizeMTU(mtu int) int {
	if mtu <= 0 {
		return DefaultTUNMTU
	}
	if mtu < MinTUNMTU {
		return MinTUNMTU
	}
	if mtu > MaxTUNMTU {
		return MaxTUNMTU
	}
	return mtu
}

// ComputeLegMSS returns per-leg TCP MSS clamping value:
//   - Local Path leg: min(tunMTU, legMTU) - 40 (IPv4 20B + TCP 20B)
//   - Worker Tunnel leg: min(tunMTU, legMTU) - 40 - WorkerTunnelOverhead (AEAD + mux framing)
func ComputeLegMSS(tunMTU, legMTU int, isWorkerTunnel bool) uint16 {
	m := NormalizeMTU(tunMTU)
	if legMTU > 0 && legMTU < m {
		m = legMTU
	}
	mss := m - 40
	if isWorkerTunnel {
		mss -= WorkerTunnelOverhead
	}
	if mss < 536 {
		mss = 536
	}
	return uint16(mss)
}

// ClampIPv4TCPMSS inspects an IPv4 TCP SYN packet in-place and clamps its MSS option
// to <= maxMSS, updating the TCP checksum via RFC 1624 incremental adjustment.
func ClampIPv4TCPMSS(pkt []byte, maxMSS uint16) bool {
	if len(pkt) < 40 || (pkt[0]>>4) != 4 {
		return false
	}
	ihl := int(pkt[0]&0x0F) * 4
	if ihl < 20 || len(pkt) < ihl+20 {
		return false
	}
	// Protocol 6 = TCP
	if pkt[9] != 6 {
		return false
	}
	tcpOff := ihl
	// Only clamp SYN packets (flags byte at tcpOff+13, SYN = 0x02)
	if pkt[tcpOff+13]&0x02 == 0 {
		return false
	}
	dataOff := int(pkt[tcpOff+12]>>4) * 4
	if dataOff <= 20 || len(pkt) < tcpOff+dataOff {
		return false
	}

	optEnd := tcpOff + dataOff
	i := tcpOff + 20
	for i < optEnd {
		kind := pkt[i]
		if kind == 0 { // EOL
			break
		}
		if kind == 1 { // NOP
			i++
			continue
		}
		if i+1 >= optEnd {
			break
		}
		optLen := int(pkt[i+1])
		if optLen < 2 || i+optLen > optEnd {
			break
		}
		if kind == 2 && optLen == 4 {
			oldMSS := binary.BigEndian.Uint16(pkt[i+2 : i+4])
			if oldMSS > maxMSS {
				binary.BigEndian.PutUint16(pkt[i+2:i+4], maxMSS)
				// RFC 1624 incremental checksum update for 16-bit aligned field
				oldCsum := binary.BigEndian.Uint16(pkt[tcpOff+16 : tcpOff+18])
				newCsum := rfc1624Update16(oldCsum, oldMSS, maxMSS)
				binary.BigEndian.PutUint16(pkt[tcpOff+16:tcpOff+18], newCsum)
				return true
			}
			return false
		}
		i += optLen
	}
	return false
}

func rfc1624Update16(oldCsum, oldVal, newVal uint16) uint16 {
	sum := uint32(^oldCsum) + uint32(^oldVal) + uint32(newVal)
	for (sum >> 16) != 0 {
		sum = (sum & 0xFFFF) + (sum >> 16)
	}
	return ^uint16(sum)
}

// BuildIPv6FailFastReply synthesizes an ICMPv6 Destination Unreachable — Administratively
// Prohibited (Type 1, Code 1) reply for any blocked IPv6 packet entering TUN so OS/apps
// fail-fast immediately to IPv4 (RFC 6555 Happy Eyeballs) without leaking IPv6 outside TUN.
func BuildIPv6FailFastReply(rawIPv6 []byte) []byte {
	// Minimum valid IPv6 header is 40 bytes.
	if len(rawIPv6) < 40 || (rawIPv6[0]>>4) != 6 {
		return nil
	}
	// Never reply to ICMPv6 error messages (NextHeader 58 with Type < 128) or multicast sources.
	srcIP := rawIPv6[8:24]
	dstIP := rawIPv6[24:40]
	if srcIP[0] == 0xFF || dstIP[0] == 0xFF {
		return nil
	}
	if rawIPv6[6] == 58 && len(rawIPv6) >= 41 && rawIPv6[40] < 128 {
		return nil
	}

	// Quote up to 128 bytes of offending IPv6 packet (well within 1280 minimum IPv6 MTU).
	quoteLen := len(rawIPv6)
	if quoteLen > 128 {
		quoteLen = 128
	}
	icmpLen := 8 + quoteLen
	out := make([]byte, 40+icmpLen)

	// IPv6 Header: Version=6, PayloadLength=icmpLen, NextHeader=58 (ICMPv6), HopLimit=64
	out[0] = 0x60
	binary.BigEndian.PutUint16(out[4:6], uint16(icmpLen))
	out[6] = 58
	out[7] = 64
	copy(out[8:24], dstIP)  // Reply Src = Original Dst
	copy(out[24:40], srcIP) // Reply Dst = Original Src

	// ICMPv6 Header: Type=1 (Dest Unreachable), Code=1 (Administratively Prohibited), Unused=0
	out[40] = 1
	out[41] = 1
	copy(out[48:], rawIPv6[:quoteLen])

	csum := icmpv6Checksum(out[8:24], out[24:40], out[40:])
	binary.BigEndian.PutUint16(out[42:44], csum)
	return out
}

func icmpv6Checksum(src, dst, icmp []byte) uint16 {
	var sum uint32
	addBytes := func(b []byte) {
		for i := 0; i+1 < len(b); i += 2 {
			sum += uint32(binary.BigEndian.Uint16(b[i : i+2]))
		}
		if len(b)%2 == 1 {
			sum += uint32(b[len(b)-1]) << 8
		}
	}
	addBytes(src)
	addBytes(dst)
	var pseudoTail [8]byte
	binary.BigEndian.PutUint32(pseudoTail[0:4], uint32(len(icmp)))
	pseudoTail[7] = 58 // ICMPv6 next header
	addBytes(pseudoTail[:])
	addBytes(icmp)

	for (sum >> 16) != 0 {
		sum = (sum & 0xFFFF) + (sum >> 16)
	}
	return ^uint16(sum)
}

// IsPrivateLocalSubnet checks whether ip belongs to LAN/USB private/link-local ranges
// used for Android < API 33 Local Subnet Bypass inside gVisor netstack.
func IsPrivateLocalSubnet(ip net.IP) bool {
	v4 := ip.To4()
	if v4 == nil {
		return false
	}
	switch {
	case v4[0] == 10: // 10.0.0.0/8 (excluding our synthetic TUN 10.250.0.0/24)
		return !(v4[1] == 250 && v4[2] == 0)
	case v4[0] == 172 && v4[1] >= 16 && v4[1] <= 31: // 172.16.0.0/12
		return true
	case v4[0] == 192 && v4[1] == 168: // 192.168.0.0/16
		return true
	case v4[0] == 169 && v4[1] == 254: // 169.254.0.0/16 (USB / link-local)
		return true
	default:
		return false
	}
}
