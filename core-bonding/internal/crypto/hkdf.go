package crypto

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"

	"golang.org/x/crypto/hkdf"
)

const (
	// SecretSize is the required length in bytes of a DUO pairingSecret (256-bit).
	SecretSize = 32
	// NonceSize is the handshake random challenge size (256-bit).
	NonceSize = 32
	// SessionKeySize is the ChaCha20-Poly1305 key size (256-bit).
	SessionKeySize = 32
	// ProtocolInfo binds HKDF derivations strictly to DUO Adaptive Bonding v1.
	ProtocolInfo = "duo-adaptive-bonding-v1"
)

var (
	ErrInvalidSecret = errors.New("pairing secret must be at least 32 bytes")
	ErrInvalidProof  = errors.New("mutual handshake authentication proof failed")
)

// SessionKeys holds distinct directional session keys derived from pairingSecret via HKDF-SHA256.
// The raw pairingSecret is NEVER used directly as a cipher key.
type SessionKeys struct {
	AuthKey [SessionKeySize]byte
	W2HKey  [SessionKeySize]byte // Worker -> Host ChaCha20-Poly1305 key
	H2WKey  [SessionKeySize]byte // Host -> Worker ChaCha20-Poly1305 key
}

// RandomBytes fills a new byte slice with cryptographically secure random bytes.
func RandomBytes(n int) ([]byte, error) {
	b := make([]byte, n)
	if _, err := io.ReadFull(rand.Reader, b); err != nil {
		return nil, err
	}
	return b, nil
}

// DeriveSessionKeys derives independent auth, Worker->Host, and Host->Worker keys
// using HKDF-SHA256 with salt = clientNonce || serverNonce and peerId context binding.
func DeriveSessionKeys(pairingSecret []byte, clientNonce, serverNonce [NonceSize]byte, workerID string) (*SessionKeys, error) {
	if len(pairingSecret) < SecretSize {
		return nil, ErrInvalidSecret
	}
	salt := make([]byte, 0, NonceSize*2)
	salt = append(salt, clientNonce[:]...)
	salt = append(salt, serverNonce[:]...)

	keys := &SessionKeys{}
	if err := hkdfExpandInto(pairingSecret, salt, ProtocolInfo+"/auth/"+workerID, keys.AuthKey[:]); err != nil {
		return nil, err
	}
	if err := hkdfExpandInto(pairingSecret, salt, ProtocolInfo+"/w2h/"+workerID, keys.W2HKey[:]); err != nil {
		return nil, err
	}
	if err := hkdfExpandInto(pairingSecret, salt, ProtocolInfo+"/h2w/"+workerID, keys.H2WKey[:]); err != nil {
		return nil, err
	}
	return keys, nil
}

func hkdfExpandInto(secret, salt []byte, info string, dst []byte) error {
	r := hkdf.New(sha256.New, secret, salt, []byte(info))
	if _, err := io.ReadFull(r, dst); err != nil {
		return fmt.Errorf("hkdf expand %s: %w", info, err)
	}
	return nil
}

// ComputeHandshakeProof returns HMAC-SHA256(authKey, role || "|" || workerID || clientNonce || serverNonce).
func ComputeHandshakeProof(authKey [SessionKeySize]byte, role, workerID string, clientNonce, serverNonce [NonceSize]byte) [32]byte {
	mac := hmac.New(sha256.New, authKey[:])
	mac.Write([]byte(role))
	mac.Write([]byte{'|'})
	mac.Write([]byte(workerID))
	mac.Write(clientNonce[:])
	mac.Write(serverNonce[:])
	var out [32]byte
	copy(out[:], mac.Sum(nil))
	return out
}

// VerifyHandshakeProof verifies a peer's proof in constant time.
func VerifyHandshakeProof(authKey [SessionKeySize]byte, role, workerID string, clientNonce, serverNonce [NonceSize]byte, got []byte) error {
	if len(got) != 32 {
		return ErrInvalidProof
	}
	expected := ComputeHandshakeProof(authKey, role, workerID, clientNonce, serverNonce)
	if !hmac.Equal(expected[:], got) {
		return ErrInvalidProof
	}
	return nil
}
