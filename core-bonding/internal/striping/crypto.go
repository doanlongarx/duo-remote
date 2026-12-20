package striping

import (
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math"
	"sync/atomic"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/hkdf"
)

const (
	// NonceSize is the 256-bit random challenge size used in Host<->VPS handshake.
	NonceSize = 32
	// SessionKeySize is the 256-bit ChaCha20-Poly1305 key size.
	SessionKeySize = 32
	// ProofSize is the 256-bit HMAC-SHA256 mutual handshake proof size.
	ProofSize = 32
	// ProtocolInfo domain-separates Phase 2 HKDF derivations from Phase 1.
	ProtocolInfo = "duo-true-bonding-vps-v2"
)

var (
	dirH2V = [4]byte{'H', '2', 'V', WireVersion}
	dirV2H = [4]byte{'V', '2', 'H', WireVersion}

	ErrInvalidPSK        = errors.New("striping: psk must be exactly 32 bytes (256-bit)")
	ErrInvalidProof      = errors.New("striping: handshake proof verification failed")
	ErrSessionMismatch   = errors.New("striping: packet sessionID mismatch")
	ErrAuthFailed        = errors.New("striping: AEAD authentication failed")
	ErrSeqExhausted      = errors.New("striping: sequence space exhausted, rekey required")
)

// VPSSessionKeys holds directional session keys derived via HKDF-SHA256 from vpsMasterKey (PSK).
// The raw PSK is NEVER used directly as a data cipher key.
type VPSSessionKeys struct {
	AuthKey [SessionKeySize]byte
	H2VKey  [SessionKeySize]byte // Host -> VPS ChaCha20-Poly1305 key
	V2HKey  [SessionKeySize]byte // VPS -> Host ChaCha20-Poly1305 key
}

// RandomBytes returns n cryptographically secure random bytes.
func RandomBytes(n int) ([]byte, error) {
	b := make([]byte, n)
	if _, err := io.ReadFull(rand.Reader, b); err != nil {
		return nil, err
	}
	return b, nil
}

// RandomUint64NonZero generates a random non-zero 64-bit identifier (e.g. SessionID).
func RandomUint64NonZero() (uint64, error) {
	var b [8]byte
	for {
		if _, err := io.ReadFull(rand.Reader, b[:]); err != nil {
			return 0, err
		}
		v := binary.BigEndian.Uint64(b[:])
		if v != 0 {
			return v, nil
		}
	}
}

// DeriveVPSSessionKeys derives independent AuthKey, H2VKey, and V2HKey using HKDF-SHA256
// with salt = hostNonce || vpsNonce and context info bound to sessionID.
func DeriveVPSSessionKeys(psk []byte, hostNonce, vpsNonce [NonceSize]byte, sessionID uint64) (*VPSSessionKeys, error) {
	if len(psk) != PSKBytes {
		return nil, ErrInvalidPSK
	}
	salt := make([]byte, 0, NonceSize*2)
	salt = append(salt, hostNonce[:]...)
	salt = append(salt, vpsNonce[:]...)

	var sidBuf [8]byte
	binary.BigEndian.PutUint64(sidBuf[:], sessionID)

	keys := &VPSSessionKeys{}
	if err := hkdfExpand(psk, salt, fmt.Sprintf("%s/auth/%x", ProtocolInfo, sidBuf), keys.AuthKey[:]); err != nil {
		return nil, err
	}
	if err := hkdfExpand(psk, salt, fmt.Sprintf("%s/h2v/%x", ProtocolInfo, sidBuf), keys.H2VKey[:]); err != nil {
		return nil, err
	}
	if err := hkdfExpand(psk, salt, fmt.Sprintf("%s/v2h/%x", ProtocolInfo, sidBuf), keys.V2HKey[:]); err != nil {
		return nil, err
	}
	return keys, nil
}

func hkdfExpand(secret, salt []byte, info string, dst []byte) error {
	r := hkdf.New(sha256.New, secret, salt, []byte(info))
	if _, err := io.ReadFull(r, dst); err != nil {
		return fmt.Errorf("striping: hkdf expand %s: %w", info, err)
	}
	return nil
}

// ComputeHandshakeProof computes HMAC-SHA256(authKey, role || "|" || sessionID || hostNonce || vpsNonce).
func ComputeHandshakeProof(authKey [SessionKeySize]byte, role string, sessionID uint64, hostNonce, vpsNonce [NonceSize]byte) [ProofSize]byte {
	var sid [8]byte
	binary.BigEndian.PutUint64(sid[:], sessionID)
	mac := hmac.New(sha256.New, authKey[:])
	mac.Write([]byte(role))
	mac.Write([]byte{'|'})
	mac.Write(sid[:])
	mac.Write(hostNonce[:])
	mac.Write(vpsNonce[:])
	var out [ProofSize]byte
	copy(out[:], mac.Sum(nil))
	return out
}

// VerifyHandshakeProof verifies a peer handshake proof in constant time.
func VerifyHandshakeProof(authKey [SessionKeySize]byte, role string, sessionID uint64, hostNonce, vpsNonce [NonceSize]byte, got []byte) error {
	if len(got) != ProofSize {
		return ErrInvalidProof
	}
	want := ComputeHandshakeProof(authKey, role, sessionID, hostNonce, vpsNonce)
	if !hmac.Equal(want[:], got) {
		return ErrInvalidProof
	}
	return nil
}

// SessionCipher provides end-to-end ChaCha20-Poly1305 encryption and 1024-bit replay protection
// for one Host<->VPS session across any number of paths (Local + Workers).
type SessionCipher struct {
	sessionID uint64
	txAEAD    cipher.AEAD
	rxAEAD    cipher.AEAD
	txDir     [4]byte
	rxDir     [4]byte
	txSeq     atomic.Uint64
	rxWindow  *duocrypto.ReplayWindow
}

// NewSessionCipher constructs a bidirectional AEAD cipher for sessionID.
// isHost=true uses H2V for TX and V2H for RX; isHost=false (VPS) uses the reverse.
func NewSessionCipher(sessionID uint64, keys *VPSSessionKeys, isHost bool) (*SessionCipher, error) {
	if sessionID == 0 {
		return nil, ErrSessionMismatch
	}
	if keys == nil {
		return nil, errors.New("striping: nil session keys")
	}
	var txKey, rxKey []byte
	var txDir, rxDir [4]byte
	if isHost {
		txKey = keys.H2VKey[:]
		rxKey = keys.V2HKey[:]
		txDir = dirH2V
		rxDir = dirV2H
	} else {
		txKey = keys.V2HKey[:]
		rxKey = keys.H2VKey[:]
		txDir = dirV2H
		rxDir = dirH2V
	}
	txAEAD, err := chacha20poly1305.New(txKey)
	if err != nil {
		return nil, err
	}
	rxAEAD, err := chacha20poly1305.New(rxKey)
	if err != nil {
		return nil, err
	}
	return &SessionCipher{
		sessionID: sessionID,
		txAEAD:    txAEAD,
		rxAEAD:    rxAEAD,
		txDir:     txDir,
		rxDir:     rxDir,
		rxWindow:  duocrypto.NewReplayWindow(),
	}, nil
}

// SessionID returns the 64-bit session identifier bound to this cipher.
func (c *SessionCipher) SessionID() uint64 {
	return c.sessionID
}

func makePacketNonce(dir [4]byte, globalSeq uint64) [chacha20poly1305.NonceSize]byte {
	var nonce [chacha20poly1305.NonceSize]byte
	copy(nonce[0:4], dir[:])
	binary.BigEndian.PutUint64(nonce[4:12], globalSeq)
	return nonce
}

// SealPacket encrypts plaintext and serializes it into the 36-byte overhead wire format:
//   [20B Header (AAD)] [16B Poly1305 Tag] [Ciphertext]
func (c *SessionCipher) SealPacket(flags uint8, pathID uint16, plaintext []byte) ([]byte, uint64, error) {
	if len(plaintext) > MaxCiphertextSize {
		return nil, 0, fmt.Errorf("%w: len=%d, max=%d", ErrPayloadTooLarge, len(plaintext), MaxCiphertextSize)
	}
	seq := c.txSeq.Add(1)
	if seq >= math.MaxUint64-1 {
		return nil, 0, ErrSeqExhausted
	}

	hdr := NewHeader(flags, pathID, c.sessionID, seq)
	out := make([]byte, TotalOverhead+len(plaintext))
	if err := EncodeHeader(out[:HeaderSize], hdr); err != nil {
		return nil, 0, err
	}

	nonce := makePacketNonce(c.txDir, seq)
	// Seal returns ciphertext || 16B tag; place tag at [20:36] and ciphertext at [36:].
	sealed := c.txAEAD.Seal(nil, nonce[:], plaintext, out[:HeaderSize])
	ctLen := len(plaintext)
	copy(out[offTag:offPayload], sealed[ctLen:])
	copy(out[offPayload:], sealed[:ctLen])
	return out, seq, nil
}

// OpenPacket verifies header, 1024-bit replay window, and ChaCha20-Poly1305 tag,
// returning the decoded Header and decrypted plaintext.
// Replay state is mutated ONLY after AEAD authentication succeeds.
func (c *SessionCipher) OpenPacket(packet []byte) (Header, []byte, error) {
	if len(packet) < TotalOverhead {
		return Header{}, nil, fmt.Errorf("%w: len=%d, need >= %d", ErrPacketTooShort, len(packet), TotalOverhead)
	}
	hdr, err := DecodeHeader(packet[:HeaderSize])
	if err != nil {
		return Header{}, nil, err
	}
	if hdr.SessionID != c.sessionID {
		return Header{}, nil, ErrSessionMismatch
	}
	payloadLen := len(packet) - TotalOverhead
	if payloadLen > MaxCiphertextSize {
		return Header{}, nil, fmt.Errorf("%w: len=%d, max=%d", ErrPayloadTooLarge, payloadLen, MaxCiphertextSize)
	}

	// Step 1: Pre-check 1024-bit sliding replay window before touching AEAD.
	if err := c.rxWindow.Check(hdr.GlobalSeq); err != nil {
		return Header{}, nil, err
	}

	// Step 2: Reassemble ciphertext || 16B tag and verify Poly1305 tag with 20B Header as AAD.
	combined := make([]byte, payloadLen+TagSize)
	copy(combined[:payloadLen], packet[offPayload:])
	copy(combined[payloadLen:], packet[offTag:offPayload])

	nonce := makePacketNonce(c.rxDir, hdr.GlobalSeq)
	plain, err := c.rxAEAD.Open(nil, nonce[:], combined, packet[:HeaderSize])
	if err != nil {
		return Header{}, nil, fmt.Errorf("%w: %v", ErrAuthFailed, err)
	}

	// Step 3: Commit sequence number ONLY after AEAD authentication succeeds.
	if err := c.rxWindow.Commit(hdr.GlobalSeq); err != nil {
		return Header{}, nil, err
	}
	return hdr, plain, nil
}
