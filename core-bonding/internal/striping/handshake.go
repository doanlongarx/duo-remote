package striping

import (
	"crypto/hmac"
	"crypto/sha256"
	"errors"
	"fmt"
)

const (
	// Control message types inside FlagControl frames.
	CtrlClientHello  byte = 0x01 // Unencrypted + MAC1(PSK), padded to prevent amplification
	CtrlCookieReply  byte = 0x02 // Unencrypted + MAC1(PSK), strictly smaller than ClientHello
	CtrlServerHello  byte = 0x03 // Unencrypted + MAC1(PSK) + HKDF ServerProof
	CtrlClientFinish byte = 0x04 // AEAD-encrypted (H2VKey) + HKDF ClientProof

	CookieSize           = 16
	ClientHelloPadSize   = 64
	ClientHelloBodySize  = 1 + NonceSize + CookieSize + ClientHelloPadSize // 113B (total 149B)
	CookieReplyBodySize  = 1 + CookieSize + 16                             // 33B  (total 69B < 149B)
	ServerHelloBodySize  = 1 + NonceSize + NonceSize + ProofSize           // 97B  (total 133B < 149B)
	ClientFinishBodySize = 1 + ProofSize                                   // 33B  (encrypted payload)

	HandshakeRoleHost = "duo-vps-host"
	HandshakeRoleVPS  = "duo-vps-relay"
)

var (
	ErrInvalidMAC1      = errors.New("striping: handshake MAC1 verification failed")
	ErrInvalidHandshake = errors.New("striping: malformed handshake control packet")
)

// ClientHelloPayload is sent by Host to initiate a VPS session (first without cookie, then with cookie).
type ClientHelloPayload struct {
	HostNonce [NonceSize]byte
	Cookie    [CookieSize]byte
}

// CookieReplyPayload is returned by VPS when MAC1 is valid but source IP has not yet proven ownership.
// Wire size is 69 bytes vs ClientHello's 149 bytes (strictly < 1x, zero DDoS amplification).
type CookieReplyPayload struct {
	Cookie          [CookieSize]byte
	HostNoncePrefix [16]byte
}

// ServerHelloPayload is returned by VPS once MAC1 and Cookie are both valid.
// Wire size is 133 bytes (< ClientHello's 149 bytes, zero DDoS amplification).
type ServerHelloPayload struct {
	SessionID   uint64
	HostNonce   [NonceSize]byte
	VPSNonce    [NonceSize]byte
	ServerProof [ProofSize]byte
}

// ClientFinishPayload is sent inside an AEAD-encrypted FlagControl frame (GlobalSeq >= 1)
// to complete mutual authentication.
type ClientFinishPayload struct {
	ClientProof [ProofSize]byte
}

// computeControlMAC1 computes the 16-byte PSK-authenticated MAC1 placed into the wire Tag field
// for pre-session control packets (ClientHello, CookieReply, ServerHello).
func computeControlMAC1(psk []byte, headerBytes []byte, body []byte) [TagSize]byte {
	mac := hmac.New(sha256.New, psk)
	mac.Write([]byte(ProtocolInfo + "/mac1|"))
	mac.Write(headerBytes)
	mac.Write(body)
	var tag [TagSize]byte
	copy(tag[:], mac.Sum(nil)[:TagSize])
	return tag
}

func marshalControlWithMAC1(psk []byte, hdr Header, body []byte) ([]byte, error) {
	if len(psk) != PSKBytes {
		return nil, ErrInvalidPSK
	}
	out := make([]byte, TotalOverhead+len(body))
	if err := EncodeHeader(out[:HeaderSize], hdr); err != nil {
		return nil, err
	}
	tag := computeControlMAC1(psk, out[:HeaderSize], body)
	copy(out[offTag:offPayload], tag[:])
	copy(out[offPayload:], body)
	return out, nil
}

func verifyControlMAC1(psk []byte, packet []byte) (Header, []byte, error) {
	if len(psk) != PSKBytes {
		return Header{}, nil, ErrInvalidPSK
	}
	if len(packet) < TotalOverhead+1 {
		return Header{}, nil, ErrPacketTooShort
	}
	hdr, err := DecodeHeader(packet[:HeaderSize])
	if err != nil {
		return Header{}, nil, err
	}
	if !hdr.HasFlag(FlagControl) {
		return Header{}, nil, ErrInvalidHandshake
	}
	body := packet[offPayload:]
	want := computeControlMAC1(psk, packet[:HeaderSize], body)
	if !hmac.Equal(want[:], packet[offTag:offPayload]) {
		return Header{}, nil, ErrInvalidMAC1
	}
	return hdr, body, nil
}

// MarshalClientHello encodes a padded, MAC1-authenticated ClientHello frame (149 bytes total).
func MarshalClientHello(psk []byte, pathID uint16, p ClientHelloPayload) ([]byte, error) {
	body := make([]byte, ClientHelloBodySize)
	body[0] = CtrlClientHello
	copy(body[1:1+NonceSize], p.HostNonce[:])
	copy(body[1+NonceSize:1+NonceSize+CookieSize], p.Cookie[:])
	// Remaining ClientHelloPadSize bytes stay zero padding to prevent DDoS amplification.
	hdr := NewHeader(FlagControl, pathID, 0, 0)
	return marshalControlWithMAC1(psk, hdr, body)
}

// UnmarshalClientHello verifies MAC1 and parses a ClientHello packet.
func UnmarshalClientHello(psk []byte, packet []byte) (Header, ClientHelloPayload, error) {
	hdr, body, err := verifyControlMAC1(psk, packet)
	if err != nil {
		return Header{}, ClientHelloPayload{}, err
	}
	if hdr.GlobalSeq != 0 || len(body) != ClientHelloBodySize || body[0] != CtrlClientHello {
		return Header{}, ClientHelloPayload{}, ErrInvalidHandshake
	}
	var out ClientHelloPayload
	copy(out.HostNonce[:], body[1:1+NonceSize])
	copy(out.Cookie[:], body[1+NonceSize:1+NonceSize+CookieSize])
	return hdr, out, nil
}

// MarshalCookieReply encodes a compact 69-byte MAC1-authenticated CookieReply frame.
func MarshalCookieReply(psk []byte, pathID uint16, p CookieReplyPayload) ([]byte, error) {
	body := make([]byte, CookieReplyBodySize)
	body[0] = CtrlCookieReply
	copy(body[1:1+CookieSize], p.Cookie[:])
	copy(body[1+CookieSize:1+CookieSize+16], p.HostNoncePrefix[:])
	hdr := NewHeader(FlagControl, pathID, 0, 0)
	return marshalControlWithMAC1(psk, hdr, body)
}

// UnmarshalCookieReply verifies MAC1 and parses a CookieReply packet.
func UnmarshalCookieReply(psk []byte, packet []byte) (Header, CookieReplyPayload, error) {
	hdr, body, err := verifyControlMAC1(psk, packet)
	if err != nil {
		return Header{}, CookieReplyPayload{}, err
	}
	if hdr.GlobalSeq != 0 || len(body) != CookieReplyBodySize || body[0] != CtrlCookieReply {
		return Header{}, CookieReplyPayload{}, ErrInvalidHandshake
	}
	var out CookieReplyPayload
	copy(out.Cookie[:], body[1:1+CookieSize])
	copy(out.HostNoncePrefix[:], body[1+CookieSize:1+CookieSize+16])
	return hdr, out, nil
}

// MarshalServerHello encodes a 133-byte MAC1-authenticated ServerHello carrying SessionID and ServerProof.
func MarshalServerHello(psk []byte, pathID uint16, p ServerHelloPayload) ([]byte, error) {
	if p.SessionID == 0 {
		return nil, fmt.Errorf("%w: zero sessionID", ErrInvalidHandshake)
	}
	body := make([]byte, ServerHelloBodySize)
	body[0] = CtrlServerHello
	off := 1
	copy(body[off:off+NonceSize], p.HostNonce[:])
	off += NonceSize
	copy(body[off:off+NonceSize], p.VPSNonce[:])
	off += NonceSize
	copy(body[off:off+ProofSize], p.ServerProof[:])

	hdr := NewHeader(FlagControl, pathID, p.SessionID, 0)
	return marshalControlWithMAC1(psk, hdr, body)
}

// UnmarshalServerHello verifies MAC1 and parses a ServerHello packet.
func UnmarshalServerHello(psk []byte, packet []byte) (Header, ServerHelloPayload, error) {
	hdr, body, err := verifyControlMAC1(psk, packet)
	if err != nil {
		return Header{}, ServerHelloPayload{}, err
	}
	if hdr.GlobalSeq != 0 || hdr.SessionID == 0 || len(body) != ServerHelloBodySize || body[0] != CtrlServerHello {
		return Header{}, ServerHelloPayload{}, ErrInvalidHandshake
	}
	var out ServerHelloPayload
	out.SessionID = hdr.SessionID
	off := 1
	copy(out.HostNonce[:], body[off:off+NonceSize])
	off += NonceSize
	copy(out.VPSNonce[:], body[off:off+NonceSize])
	off += NonceSize
	copy(out.ServerProof[:], body[off:off+ProofSize])
	return hdr, out, nil
}

// EncodeClientFinishPlaintext builds the 33-byte plaintext body for the AEAD-encrypted ClientFinish packet.
func EncodeClientFinishPlaintext(p ClientFinishPayload) []byte {
	b := make([]byte, ClientFinishBodySize)
	b[0] = CtrlClientFinish
	copy(b[1:], p.ClientProof[:])
	return b
}

// DecodeClientFinishPlaintext parses the decrypted ClientFinish payload.
func DecodeClientFinishPlaintext(plain []byte) (ClientFinishPayload, error) {
	if len(plain) != ClientFinishBodySize || plain[0] != CtrlClientFinish {
		return ClientFinishPayload{}, ErrInvalidHandshake
	}
	var out ClientFinishPayload
	copy(out.ClientProof[:], plain[1:])
	return out, nil
}
