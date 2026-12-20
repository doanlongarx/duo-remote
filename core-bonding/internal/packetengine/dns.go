package packetengine

import (
	"context"
	"net"
	"time"
)

// DNSResolver handles intercepted UDP :53 queries strictly via bound physical NIC sockets
// (Layer 1 lowest-RTT Local Path) to prevent DNS leak outside TUN and prevent DNS routing loops.
type DNSResolver struct {
	FallbackUpstream string
	Timeout          time.Duration
	ListenLocalUDP   func(ctx context.Context, pathID string) (net.PacketConn, error)
}

// Exchange forwards a single raw DNS UDP query over a physical-bound socket and returns the reply.
func (d *DNSResolver) Exchange(ctx context.Context, pathID string, originalDstIP net.IP, query []byte) ([]byte, error) {
	timeout := d.Timeout
	if timeout <= 0 {
		timeout = 3 * time.Second
	}
	target := d.FallbackUpstream
	if target == "" {
		target = "1.1.1.1:53"
	}
	// If the app explicitly queried a public DNS server (not a synthetic TUN/private address), honor it.
	if originalDstIP != nil && !IsPrivateLocalSubnet(originalDstIP) && !originalDstIP.IsLoopback() &&
		!(originalDstIP.To4() != nil && originalDstIP.To4()[0] == 10 && originalDstIP.To4()[1] == 250) {
		target = net.JoinHostPort(originalDstIP.String(), "53")
	}

	udpAddr, err := net.ResolveUDPAddr("udp4", target)
	if err != nil {
		return nil, err
	}

	var pc net.PacketConn
	if d.ListenLocalUDP != nil {
		pc, err = d.ListenLocalUDP(ctx, pathID)
	} else {
		pc, err = net.ListenPacket("udp4", ":0")
	}
	if err != nil {
		return nil, err
	}
	defer pc.Close()

	_ = pc.SetDeadline(time.Now().Add(timeout))
	if _, err := pc.WriteTo(query, udpAddr); err != nil {
		return nil, err
	}
	buf := make([]byte, 4096)
	n, _, err := pc.ReadFrom(buf)
	if err != nil {
		return nil, err
	}
	return buf[:n], nil
}
