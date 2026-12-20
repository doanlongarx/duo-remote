package socks

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"sync"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/netif"
)

const (
	Version5 = 0x05

	AuthNone       = 0x00
	AuthNoAccepted = 0xFF

	CmdConnect      = 0x01
	CmdUDPAssociate = 0x03

	AtypIPv4   = 0x01
	AtypDomain = 0x03
	AtypIPv6   = 0x04

	RepSucceeded       = 0x00
	RepGeneralFailure  = 0x01
	RepNotAllowed      = 0x02 // SSRF / ruleset rejection
	RepNetworkUnreach  = 0x03
	RepHostUnreach     = 0x04
	RepConnRefused     = 0x05
	RepCmdNotSupported = 0x07
	RepAtypNotSupport  = 0x08

	MaxUDPFrameSize = 65535
)

// Server handles SOCKS5 (TCP CONNECT + in-stream UDP ASSOCIATE) strictly over
// pre-authenticated multiplexed tunnel streams from Host.
// It NEVER binds or listens on any public/LAN/WAN network port.
type Server struct {
	Policy       Policy
	DialContext  func(ctx context.Context, network, address string) (net.Conn, error)
	ListenPacket func(ctx context.Context, network, address string) (net.PacketConn, error)
	Resolver     *net.Resolver
	DialTimeout  time.Duration
}

// NewServer creates an in-tunnel SOCKS5 server with strict Anti-SSRF protection enabled by default.
func NewServer() *Server {
	return &Server{
		Policy:      DefaultPolicy(),
		DialTimeout: 10 * time.Second,
	}
}

// BindWAN binds all outbound TCP CONNECT and UDP ASSOCIATE WAN sockets to a specific
// physical interface (Windows IP_UNICAST_IF via ifIndex, or Android Cellular Network via fdBinder).
func (s *Server) BindWAN(ifIndex int, fdBinder netif.FdBinder) {
	if ifIndex <= 0 && fdBinder == nil {
		return
	}
	dialer := netif.NewBoundDialer(ifIndex, fdBinder, s.DialTimeout)
	lc := netif.NewBoundListenConfig(ifIndex, fdBinder)
	s.DialContext = dialer.DialContext
	s.ListenPacket = lc.ListenPacket
}

// ServeStream serves a single multiplexed tunnel stream using SOCKS5 framing.
func (s *Server) ServeStream(ctx context.Context, stream io.ReadWriteCloser) error {
	defer stream.Close()

	// 1. Greeting: [VER=5 | NMETHODS | METHODS...]
	var hdr [2]byte
	if _, err := io.ReadFull(stream, hdr[:]); err != nil {
		return err
	}
	if hdr[0] != Version5 {
		return fmt.Errorf("unsupported socks version %d", hdr[0])
	}
	methods := make([]byte, int(hdr[1]))
	if _, err := io.ReadFull(stream, methods); err != nil {
		return err
	}
	hasNoAuth := false
	for _, m := range methods {
		if m == AuthNone {
			hasNoAuth = true
			break
		}
	}
	if !hasNoAuth {
		_, _ = stream.Write([]byte{Version5, AuthNoAccepted})
		return errors.New("socks: client did not offer NO_AUTH inside encrypted tunnel")
	}
	if _, err := stream.Write([]byte{Version5, AuthNone}); err != nil {
		return err
	}

	// 2. Request: [VER=5 | CMD | RSV=0 | ATYP | DST.ADDR | DST.PORT]
	var reqHdr [4]byte
	if _, err := io.ReadFull(stream, reqHdr[:]); err != nil {
		return err
	}
	if reqHdr[0] != Version5 {
		return fmt.Errorf("invalid socks request version %d", reqHdr[0])
	}
	cmd := reqHdr[1]
	atyp := reqHdr[3]
	host, port, err := readAddress(stream, atyp)
	if err != nil {
		_ = writeReply(stream, RepAtypNotSupport, net.IPv4zero, 0)
		return err
	}

	switch cmd {
	case CmdConnect:
		return s.handleConnect(ctx, stream, atyp, host, port)
	case CmdUDPAssociate:
		return s.handleUDPAssociate(ctx, stream)
	default:
		_ = writeReply(stream, RepCmdNotSupported, net.IPv4zero, 0)
		return fmt.Errorf("unsupported socks cmd %d", cmd)
	}
}

func (s *Server) resolveAndValidate(ctx context.Context, atyp byte, host string) (net.IP, error) {
	if atyp == AtypIPv4 || atyp == AtypIPv6 {
		ip := net.ParseIP(host)
		if err := s.Policy.check(ip); err != nil {
			return nil, err
		}
		return ip, nil
	}
	resolver := s.Resolver
	if resolver == nil {
		resolver = net.DefaultResolver
	}
	ips, err := resolver.LookupIP(ctx, "ip", host)
	if err != nil || len(ips) == 0 {
		return nil, fmt.Errorf("dns lookup failed for %s: %w", host, err)
	}
	// Anti-DNS-Rebinding: reject if ANY resolved IP is blocked; pin the validated IP for dialing.
	var chosen net.IP
	for _, ip := range ips {
		if err := s.Policy.check(ip); err != nil {
			return nil, err
		}
		if chosen == nil || (chosen.To4() == nil && ip.To4() != nil) {
			chosen = ip
		}
	}
	return chosen, nil
}

func (s *Server) handleConnect(ctx context.Context, stream io.ReadWriteCloser, atyp byte, host string, port uint16) error {
	timeout := s.DialTimeout
	if timeout <= 0 {
		timeout = 10 * time.Second
	}
	dialCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()

	targetIP, err := s.resolveAndValidate(dialCtx, atyp, host)
	if err != nil {
		if errors.Is(err, ErrSSRFBlocked) {
			_ = writeReply(stream, RepNotAllowed, net.IPv4zero, 0)
		} else {
			_ = writeReply(stream, RepHostUnreach, net.IPv4zero, 0)
		}
		return err
	}

	// Dial the pinned validated IP directly (prevents DNS rebinding TOCTOU).
	dialAddr := net.JoinHostPort(targetIP.String(), strconv.Itoa(int(port)))
	dialFn := s.DialContext
	if dialFn == nil {
		d := &net.Dialer{Timeout: timeout}
		dialFn = d.DialContext
	}
	upstream, err := dialFn(dialCtx, "tcp", dialAddr)
	if err != nil {
		_ = writeReply(stream, RepConnRefused, net.IPv4zero, 0)
		return err
	}
	defer upstream.Close()

	bindIP := net.IPv4zero
	var bindPort uint16
	if ta, ok := upstream.LocalAddr().(*net.TCPAddr); ok {
		bindIP = ta.IP
		bindPort = uint16(ta.Port)
	}
	if err := writeReply(stream, RepSucceeded, bindIP, bindPort); err != nil {
		return err
	}

	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		_, _ = io.Copy(upstream, stream)
		if cw, ok := upstream.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		}
	}()
	_, _ = io.Copy(stream, upstream)
	if cw, ok := stream.(interface{ CloseWrite() error }); ok {
		_ = cw.CloseWrite()
	}
	wg.Wait()
	_ = upstream.Close()
	return nil
}

// handleUDPAssociate implements tunnel-encapsulated RFC 1928 UDP ASSOCIATE:
// No listening port is exposed toward Host; instead, after the SOCKS5 success reply,
// UDP datagrams travel over the SAME authenticated multiplexed stream framed as:
// [2B frameLen][RSV(2)=0x0000 | FRAG(1)=0x00 | ATYP | DST.ADDR | DST.PORT | PAYLOAD].
func (s *Server) handleUDPAssociate(ctx context.Context, stream io.ReadWriteCloser) error {
	listenFn := s.ListenPacket
	if listenFn == nil {
		lc := &net.ListenConfig{}
		listenFn = lc.ListenPacket
	}
	// Ephemeral outbound-only UDP socket bound to OS-assigned port (used only to send/receive WAN datagrams).
	pc, err := listenFn(ctx, "udp", ":0")
	if err != nil {
		_ = writeReply(stream, RepGeneralFailure, net.IPv4zero, 0)
		return err
	}
	defer pc.Close()

	if err := writeReply(stream, RepSucceeded, net.IPv4zero, 0); err != nil {
		return err
	}

	var writeMu sync.Mutex
	done := make(chan struct{})
	defer close(done)

	// Inbound WAN UDP replies -> Host via multiplexed tunnel stream
	go func() {
		buf := make([]byte, 65535)
		for {
			n, from, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			ua, ok := from.(*net.UDPAddr)
			if !ok {
				continue
			}
			pkt, err := EncodeUDPDatagram(ua.IP, uint16(ua.Port), buf[:n])
			if err != nil {
				continue
			}
			writeMu.Lock()
			err = writeFramedUDP(stream, pkt)
			writeMu.Unlock()
			if err != nil {
				return
			}
		}
	}()

	// Outbound Host tunnel stream -> Anti-SSRF check -> WAN UDP socket
	for {
		pkt, err := readFramedUDP(stream)
		if err != nil {
			if errors.Is(err, io.EOF) {
				return nil
			}
			return err
		}
		atyp, dstHost, dstPort, payload, err := DecodeUDPDatagram(pkt)
		if err != nil {
			continue
		}
		dstIP, err := s.resolveAndValidate(ctx, atyp, dstHost)
		if err != nil {
			// Silently drop SSRF-blocked UDP datagrams without closing other valid flows, or report via error?
			// If SSRF blocked, reject cleanly by closing stream with ErrSSRFBlocked so Host/audit sees violation.
			if errors.Is(err, ErrSSRFBlocked) {
				return err
			}
			continue
		}
		_, _ = pc.WriteTo(payload, &net.UDPAddr{IP: dstIP, Port: int(dstPort)})
	}
}

func readAddress(r io.Reader, atyp byte) (string, uint16, error) {
	var host string
	switch atyp {
	case AtypIPv4:
		var ip [4]byte
		if _, err := io.ReadFull(r, ip[:]); err != nil {
			return "", 0, err
		}
		host = net.IP(ip[:]).String()
	case AtypIPv6:
		var ip [16]byte
		if _, err := io.ReadFull(r, ip[:]); err != nil {
			return "", 0, err
		}
		host = net.IP(ip[:]).String()
	case AtypDomain:
		var l [1]byte
		if _, err := io.ReadFull(r, l[:]); err != nil {
			return "", 0, err
		}
		dom := make([]byte, int(l[0]))
		if _, err := io.ReadFull(r, dom); err != nil {
			return "", 0, err
		}
		host = string(dom)
	default:
		return "", 0, fmt.Errorf("unsupported atyp %d", atyp)
	}
	var portBuf [2]byte
	if _, err := io.ReadFull(r, portBuf[:]); err != nil {
		return "", 0, err
	}
	return host, binary.BigEndian.Uint16(portBuf[:]), nil
}

func writeReply(w io.Writer, rep byte, ip net.IP, port uint16) error {
	if ip4 := ip.To4(); ip4 != nil {
		var buf [10]byte
		buf[0] = Version5
		buf[1] = rep
		buf[2] = 0x00
		buf[3] = AtypIPv4
		copy(buf[4:8], ip4)
		binary.BigEndian.PutUint16(buf[8:10], port)
		_, err := w.Write(buf[:])
		return err
	}
	ip16 := ip.To16()
	if ip16 == nil {
		ip16 = net.IPv4zero.To4()
		var buf [10]byte
		buf[0] = Version5
		buf[1] = rep
		buf[3] = AtypIPv4
		copy(buf[4:8], ip16)
		binary.BigEndian.PutUint16(buf[8:10], port)
		_, err := w.Write(buf[:])
		return err
	}
	var buf [22]byte
	buf[0] = Version5
	buf[1] = rep
	buf[2] = 0x00
	buf[3] = AtypIPv6
	copy(buf[4:20], ip16)
	binary.BigEndian.PutUint16(buf[20:22], port)
	_, err := w.Write(buf[:])
	return err
}

// EncodeUDPDatagram builds an RFC 1928 SOCKS5 UDP packet (RSV=0, FRAG=0).
func EncodeUDPDatagram(ip net.IP, port uint16, payload []byte) ([]byte, error) {
	if ip4 := ip.To4(); ip4 != nil {
		out := make([]byte, 10+len(payload))
		out[3] = AtypIPv4
		copy(out[4:8], ip4)
		binary.BigEndian.PutUint16(out[8:10], port)
		copy(out[10:], payload)
		return out, nil
	}
	ip16 := ip.To16()
	if ip16 == nil {
		return nil, errors.New("invalid udp ip")
	}
	out := make([]byte, 22+len(payload))
	out[3] = AtypIPv6
	copy(out[4:20], ip16)
	binary.BigEndian.PutUint16(out[20:22], port)
	copy(out[22:], payload)
	return out, nil
}

// EncodeUDPDatagramHost builds an RFC 1928 SOCKS5 UDP packet for IP or domain host.
func EncodeUDPDatagramHost(host string, port uint16, payload []byte) ([]byte, error) {
	if ip := net.ParseIP(host); ip != nil {
		return EncodeUDPDatagram(ip, port, payload)
	}
	if len(host) == 0 || len(host) > 255 {
		return nil, errors.New("invalid udp domain length")
	}
	out := make([]byte, 4+1+len(host)+2+len(payload))
	out[3] = AtypDomain
	out[4] = byte(len(host))
	copy(out[5:5+len(host)], host)
	binary.BigEndian.PutUint16(out[5+len(host):7+len(host)], port)
	copy(out[7+len(host):], payload)
	return out, nil
}

// DecodeUDPDatagram parses an RFC 1928 SOCKS5 UDP packet.
func DecodeUDPDatagram(pkt []byte) (atyp byte, host string, port uint16, payload []byte, err error) {
	if len(pkt) < 10 || pkt[2] != 0x00 {
		return 0, "", 0, nil, errors.New("invalid socks5 udp datagram")
	}
	atyp = pkt[3]
	off := 4
	switch atyp {
	case AtypIPv4:
		if len(pkt) < off+6 {
			return 0, "", 0, nil, io.ErrUnexpectedEOF
		}
		host = net.IP(pkt[off : off+4]).String()
		off += 4
	case AtypIPv6:
		if len(pkt) < off+18 {
			return 0, "", 0, nil, io.ErrUnexpectedEOF
		}
		host = net.IP(pkt[off : off+16]).String()
		off += 16
	case AtypDomain:
		if len(pkt) < off+1 {
			return 0, "", 0, nil, io.ErrUnexpectedEOF
		}
		dl := int(pkt[off])
		off++
		if len(pkt) < off+dl+2 {
			return 0, "", 0, nil, io.ErrUnexpectedEOF
		}
		host = string(pkt[off : off+dl])
		off += dl
	default:
		return 0, "", 0, nil, fmt.Errorf("unsupported udp atyp %d", atyp)
	}
	port = binary.BigEndian.Uint16(pkt[off : off+2])
	off += 2
	return atyp, host, port, pkt[off:], nil
}

func writeFramedUDP(w io.Writer, pkt []byte) error {
	if len(pkt) > MaxUDPFrameSize {
		return errors.New("udp frame too large")
	}
	var l [2]byte
	binary.BigEndian.PutUint16(l[:], uint16(len(pkt)))
	if _, err := w.Write(l[:]); err != nil {
		return err
	}
	_, err := w.Write(pkt)
	return err
}

func readFramedUDP(r io.Reader) ([]byte, error) {
	var l [2]byte
	if _, err := io.ReadFull(r, l[:]); err != nil {
		return nil, err
	}
	buf := make([]byte, int(binary.BigEndian.Uint16(l[:])))
	if _, err := io.ReadFull(r, buf); err != nil {
		return nil, err
	}
	return buf, nil
}
