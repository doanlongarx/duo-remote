package socks

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
)

// ReplyError reports a non-zero SOCKS5 reply status (e.g. RepNotAllowed for SSRF).
type ReplyError struct {
	Code byte
}

func (e *ReplyError) Error() string {
	return fmt.Sprintf("socks5 reply error code 0x%02x", e.Code)
}

// ClientConnect performs SOCKS5 greeting + TCP CONNECT over an open multiplexed stream.
func ClientConnect(stream io.ReadWriteCloser, host string, port uint16) (io.ReadWriteCloser, error) {
	if err := clientHandshake(stream); err != nil {
		_ = stream.Close()
		return nil, err
	}
	if err := sendRequest(stream, CmdConnect, host, port); err != nil {
		_ = stream.Close()
		return nil, err
	}
	if err := readReply(stream); err != nil {
		_ = stream.Close()
		return nil, err
	}
	return stream, nil
}

// UDPRelayConn relays UDP datagrams over an authenticated SOCKS5 UDP ASSOCIATE tunnel stream.
type UDPRelayConn struct {
	stream io.ReadWriteCloser
}

// ClientUDPAssociate opens a tunnel-encapsulated SOCKS5 UDP ASSOCIATE session over stream.
func ClientUDPAssociate(stream io.ReadWriteCloser) (*UDPRelayConn, error) {
	if err := clientHandshake(stream); err != nil {
		_ = stream.Close()
		return nil, err
	}
	if err := sendRequest(stream, CmdUDPAssociate, "0.0.0.0", 0); err != nil {
		_ = stream.Close()
		return nil, err
	}
	if err := readReply(stream); err != nil {
		_ = stream.Close()
		return nil, err
	}
	return &UDPRelayConn{stream: stream}, nil
}

// WriteDatagram sends a UDP datagram to dstHost:dstPort through the Worker SOCKS5 relay.
func (c *UDPRelayConn) WriteDatagram(dstHost string, dstPort uint16, payload []byte) error {
	pkt, err := EncodeUDPDatagramHost(dstHost, dstPort, payload)
	if err != nil {
		return err
	}
	return writeFramedUDP(c.stream, pkt)
}

// ReadDatagram reads the next UDP reply datagram from the Worker SOCKS5 relay.
func (c *UDPRelayConn) ReadDatagram() (srcHost string, srcPort uint16, payload []byte, err error) {
	pkt, err := readFramedUDP(c.stream)
	if err != nil {
		return "", 0, nil, err
	}
	_, srcHost, srcPort, payload, err = DecodeUDPDatagram(pkt)
	return srcHost, srcPort, payload, err
}

// Close terminates the UDP association stream.
func (c *UDPRelayConn) Close() error {
	return c.stream.Close()
}

func clientHandshake(rw io.ReadWriter) error {
	if _, err := rw.Write([]byte{Version5, 1, AuthNone}); err != nil {
		return err
	}
	var resp [2]byte
	if _, err := io.ReadFull(rw, resp[:]); err != nil {
		return err
	}
	if resp[0] != Version5 || resp[1] != AuthNone {
		return errors.New("socks5 greeting rejected")
	}
	return nil
}

func sendRequest(w io.Writer, cmd byte, host string, port uint16) error {
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			var buf [10]byte
			buf[0] = Version5
			buf[1] = cmd
			buf[3] = AtypIPv4
			copy(buf[4:8], ip4)
			binary.BigEndian.PutUint16(buf[8:10], port)
			_, err := w.Write(buf[:])
			return err
		}
		ip16 := ip.To16()
		var buf [22]byte
		buf[0] = Version5
		buf[1] = cmd
		buf[3] = AtypIPv6
		copy(buf[4:20], ip16)
		binary.BigEndian.PutUint16(buf[20:22], port)
		_, err := w.Write(buf[:])
		return err
	}
	if len(host) == 0 || len(host) > 255 {
		return fmt.Errorf("invalid target host %q", host)
	}
	buf := make([]byte, 4+1+len(host)+2)
	buf[0] = Version5
	buf[1] = cmd
	buf[3] = AtypDomain
	buf[4] = byte(len(host))
	copy(buf[5:5+len(host)], host)
	binary.BigEndian.PutUint16(buf[5+len(host):7+len(host)], port)
	_, err := w.Write(buf)
	return err
}

func readReply(r io.Reader) error {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return err
	}
	if hdr[0] != Version5 {
		return fmt.Errorf("invalid socks5 reply version %d", hdr[0])
	}
	if _, _, err := readAddress(r, hdr[3]); err != nil {
		return err
	}
	if hdr[1] != RepSucceeded {
		return &ReplyError{Code: hdr[1]}
	}
	return nil
}

// ParseHostPort splits host:port returning uint16 port.
func ParseHostPort(addr string) (string, uint16, error) {
	h, pStr, err := net.SplitHostPort(addr)
	if err != nil {
		return "", 0, err
	}
	p, err := strconv.Atoi(pStr)
	if err != nil || p < 0 || p > 65535 {
		return "", 0, fmt.Errorf("invalid port %q", pStr)
	}
	return h, uint16(p), nil
}
