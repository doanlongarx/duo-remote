package striping

import (
	"bytes"
	"encoding/hex"
	"errors"
	"testing"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
)

func TestHKDFDerivationAndSessionCipherAEADReplay(t *testing.T) {
	pskHex, err := GeneratePSKHex()
	if err != nil {
		t.Fatalf("GeneratePSKHex: %v", err)
	}
	psk, _ := hex.DecodeString(pskHex)

	var hostNonce, vpsNonce [NonceSize]byte
	hn, _ := RandomBytes(NonceSize)
	vn, _ := RandomBytes(NonceSize)
	copy(hostNonce[:], hn)
	copy(vpsNonce[:], vn)

	const sessionID uint64 = 0xCAFEBABE12345678
	keys, err := DeriveVPSSessionKeys(psk, hostNonce, vpsNonce, sessionID)
	if err != nil {
		t.Fatalf("DeriveVPSSessionKeys: %v", err)
	}
	if bytes.Equal(keys.H2VKey[:], psk) || bytes.Equal(keys.V2HKey[:], psk) || bytes.Equal(keys.AuthKey[:], psk) {
		t.Fatal("derived session keys must never equal raw PSK")
	}
	if bytes.Equal(keys.H2VKey[:], keys.V2HKey[:]) {
		t.Fatal("directional keys H2V and V2H must differ")
	}

	// Mutual proof verification
	serverProof := ComputeHandshakeProof(keys.AuthKey, HandshakeRoleVPS, sessionID, hostNonce, vpsNonce)
	if err := VerifyHandshakeProof(keys.AuthKey, HandshakeRoleVPS, sessionID, hostNonce, vpsNonce, serverProof[:]); err != nil {
		t.Fatalf("valid server proof rejected: %v", err)
	}
	serverProof[0] ^= 0x01
	if err := VerifyHandshakeProof(keys.AuthKey, HandshakeRoleVPS, sessionID, hostNonce, vpsNonce, serverProof[:]); !errors.Is(err, ErrInvalidProof) {
		t.Fatalf("tampered proof expected ErrInvalidProof, got %v", err)
	}

	hostCipher, err := NewSessionCipher(sessionID, keys, true)
	if err != nil {
		t.Fatalf("NewSessionCipher(host): %v", err)
	}
	vpsCipher, err := NewSessionCipher(sessionID, keys, false)
	if err != nil {
		t.Fatalf("NewSessionCipher(vps): %v", err)
	}

	plaintext := []byte("TOP-SECRET-IPV4-PAYLOAD-1234567890")
	wirePkt, seq, err := hostCipher.SealPacket(FlagData, 2, plaintext)
	if err != nil {
		t.Fatalf("SealPacket: %v", err)
	}
	if seq != 1 {
		t.Fatalf("expected seq=1, got %d", seq)
	}
	if len(wirePkt) != TotalOverhead+len(plaintext) {
		t.Fatalf("wirePkt len=%d, want %d", len(wirePkt), TotalOverhead+len(plaintext))
	}
	if bytes.Contains(wirePkt, plaintext) {
		t.Fatal("wirePkt must not contain plaintext")
	}

	// Tampering header (AAD) or tag must fail BEFORE committing replay window.
	tamperedAAD := append([]byte(nil), wirePkt...)
	tamperedAAD[offPathID+1] ^= 0xFF
	if _, _, err := vpsCipher.OpenPacket(tamperedAAD); !errors.Is(err, ErrAuthFailed) {
		t.Fatalf("tampered AAD expected ErrAuthFailed, got %v", err)
	}
	tamperedTag := append([]byte(nil), wirePkt...)
	tamperedTag[offTag] ^= 0x01
	if _, _, err := vpsCipher.OpenPacket(tamperedTag); !errors.Is(err, ErrAuthFailed) {
		t.Fatalf("tampered tag expected ErrAuthFailed, got %v", err)
	}

	// Authentic packet must still succeed because tampered copies did NOT advance replay window.
	hdr, dec, err := vpsCipher.OpenPacket(wirePkt)
	if err != nil {
		t.Fatalf("authentic OpenPacket failed after tampered probes: %v", err)
	}
	if hdr.PathID != 2 || hdr.GlobalSeq != 1 || !bytes.Equal(dec, plaintext) {
		t.Fatalf("unexpected decoded packet: hdr=%+v plain=%q", hdr, dec)
	}

	// Exact replay must be rejected by 1024-bit ReplayWindow.
	if _, _, err := vpsCipher.OpenPacket(wirePkt); !errors.Is(err, duocrypto.ErrReplayDuplicate) {
		t.Fatalf("replay expected ErrReplayDuplicate, got %v", err)
	}
}

func TestHandshakePacketsAntiAmplificationSizes(t *testing.T) {
	pskHex, _ := GeneratePSKHex()
	psk, _ := hex.DecodeString(pskHex)

	var hn, vn [NonceSize]byte
	var cookie [CookieSize]byte
	var prefix [16]byte
	var proof [ProofSize]byte

	ch, err := MarshalClientHello(psk, 0, ClientHelloPayload{HostNonce: hn, Cookie: cookie})
	if err != nil {
		t.Fatalf("MarshalClientHello: %v", err)
	}
	cr, err := MarshalCookieReply(psk, 0, CookieReplyPayload{Cookie: cookie, HostNoncePrefix: prefix})
	if err != nil {
		t.Fatalf("MarshalCookieReply: %v", err)
	}
	sh, err := MarshalServerHello(psk, 0, ServerHelloPayload{SessionID: 42, HostNonce: hn, VPSNonce: vn, ServerProof: proof})
	if err != nil {
		t.Fatalf("MarshalServerHello: %v", err)
	}

	if len(cr) >= len(ch) {
		t.Fatalf("CookieReply (%dB) must be strictly smaller than ClientHello (%dB) to prevent DDoS amplification", len(cr), len(ch))
	}
	if len(sh) >= len(ch) {
		t.Fatalf("ServerHello (%dB) must be strictly smaller than ClientHello (%dB) to prevent DDoS amplification", len(sh), len(ch))
	}

	// Wrong PSK must fail MAC1.
	wrongPSK := append([]byte(nil), psk...)
	wrongPSK[0] ^= 0xFF
	if _, _, err := UnmarshalClientHello(wrongPSK, ch); !errors.Is(err, ErrInvalidMAC1) {
		t.Fatalf("wrong PSK expected ErrInvalidMAC1, got %v", err)
	}
}
