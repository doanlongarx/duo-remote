package crypto

import (
	"bytes"
	"errors"
	"testing"
)

func TestHKDFDerivationAndMutualProof(t *testing.T) {
	if IsCryptoDisabledInBuild() {
		t.Fatal("release build must NEVER allow plaintext bypass")
	}
	secret, err := RandomBytes(SecretSize)
	if err != nil {
		t.Fatal(err)
	}
	var cNonce, sNonce, sNonce2 [NonceSize]byte
	copy(cNonce[:], mustRand(t, NonceSize))
	copy(sNonce[:], mustRand(t, NonceSize))
	copy(sNonce2[:], mustRand(t, NonceSize))

	k1, err := DeriveSessionKeys(secret, cNonce, sNonce, "and-worker-1")
	if err != nil {
		t.Fatalf("DeriveSessionKeys failed: %v", err)
	}
	// Session keys MUST NOT equal raw pairingSecret and MUST be mutually distinct.
	if bytes.Equal(k1.W2HKey[:], secret) || bytes.Equal(k1.H2WKey[:], secret) || bytes.Equal(k1.AuthKey[:], secret) {
		t.Fatal("derived key equals raw pairing secret")
	}
	if bytes.Equal(k1.W2HKey[:], k1.H2WKey[:]) || bytes.Equal(k1.W2HKey[:], k1.AuthKey[:]) {
		t.Fatal("derived directional keys must be distinct")
	}

	// Fresh server nonce MUST produce completely different session keys.
	k2, err := DeriveSessionKeys(secret, cNonce, sNonce2, "and-worker-1")
	if err != nil {
		t.Fatal(err)
	}
	if bytes.Equal(k1.W2HKey[:], k2.W2HKey[:]) {
		t.Fatal("session keys must rotate with nonces")
	}

	proof := ComputeHandshakeProof(k1.AuthKey, "host", "and-worker-1", cNonce, sNonce)
	if err := VerifyHandshakeProof(k1.AuthKey, "host", "and-worker-1", cNonce, sNonce, proof[:]); err != nil {
		t.Fatalf("valid proof rejected: %v", err)
	}
	if err := VerifyHandshakeProof(k1.AuthKey, "worker", "and-worker-1", cNonce, sNonce, proof[:]); !errors.Is(err, ErrInvalidProof) {
		t.Fatalf("role confusion should fail, got: %v", err)
	}
}

func TestAEADSealOpenTamperAndReplayProtection(t *testing.T) {
	secret := mustRand(t, SecretSize)
	var cNonce, sNonce [NonceSize]byte
	copy(cNonce[:], mustRand(t, NonceSize))
	copy(sNonce[:], mustRand(t, NonceSize))

	keys, err := DeriveSessionKeys(secret, cNonce, sNonce, "and-mna-al00")
	if err != nil {
		t.Fatal(err)
	}
	workerCh, err := NewChannel(keys, false)
	if err != nil {
		t.Fatal(err)
	}
	hostCh, err := NewChannel(keys, true)
	if err != nil {
		t.Fatal(err)
	}

	// 1. Seal & Open valid packet
	msg := []byte("duo-adaptive-bonding-payload")
	frame1, seq1, err := workerCh.SealFrame(0x01, msg)
	if err != nil {
		t.Fatal(err)
	}
	if seq1 != 1 {
		t.Fatalf("expected seq 1, got %d", seq1)
	}
	ft, seq, plain, err := hostCh.OpenFrame(frame1)
	if err != nil || ft != 0x01 || seq != 1 || !bytes.Equal(plain, msg) {
		t.Fatalf("open failed: ft=%d seq=%d plain=%q err=%v", ft, seq, plain, err)
	}

	// 2. Exact Replay MUST be rejected!
	if _, _, _, err := hostCh.OpenFrame(frame1); !errors.Is(err, ErrReplayDuplicate) {
		t.Fatalf("expected ErrReplayDuplicate on replay, got: %v", err)
	}

	// 3. Tampered ciphertext MUST fail AEAD tag AND MUST NOT advance replay window!
	frame2, _, err := workerCh.SealFrame(0x01, []byte("second"))
	if err != nil {
		t.Fatal(err)
	}
	tampered := append([]byte(nil), frame2...)
	tampered[len(tampered)-1] ^= 0xFF
	if _, _, _, err := hostCh.OpenFrame(tampered); !errors.Is(err, ErrAuthFailed) {
		t.Fatalf("expected ErrAuthFailed on tampered packet, got: %v", err)
	}
	// Original authentic frame2 must still succeed because tampered packet did not poison window.
	if _, _, plain2, err := hostCh.OpenFrame(frame2); err != nil || string(plain2) != "second" {
		t.Fatalf("authentic frame2 rejected after tampered attempt: %v", err)
	}

	// 4. Out-of-order within window (1024) accepted once, replayed rejected; too-old rejected.
	frame3, _, _ := workerCh.SealFrame(0x02, []byte("third"))
	var latestFrame []byte
	for i := 0; i < 10; i++ {
		latestFrame, _, _ = workerCh.SealFrame(0x02, []byte("burst"))
	}
	if _, _, _, err := hostCh.OpenFrame(latestFrame); err != nil {
		t.Fatalf("latest frame should succeed: %v", err)
	}
	if _, _, p3, err := hostCh.OpenFrame(frame3); err != nil || string(p3) != "third" {
		t.Fatalf("in-window out-of-order frame3 should succeed: %v", err)
	}
	if _, _, _, err := hostCh.OpenFrame(frame3); !errors.Is(err, ErrReplayDuplicate) {
		t.Fatalf("replayed out-of-order frame3 must fail, got: %v", err)
	}

	// Advance past sliding window (1024)
	staleFrame, _, _ := workerCh.SealFrame(0x02, []byte("stale"))
	var farFrame []byte
	for i := 0; i < ReplayWindowSize+5; i++ {
		farFrame, _, _ = workerCh.SealFrame(0x02, []byte("far"))
	}
	if _, _, _, err := hostCh.OpenFrame(farFrame); err != nil {
		t.Fatalf("far frame should succeed: %v", err)
	}
	if _, _, _, err := hostCh.OpenFrame(staleFrame); !errors.Is(err, ErrReplayTooOld) {
		t.Fatalf("stale frame outside 1024 window must fail with ErrReplayTooOld, got: %v", err)
	}
}

func mustRand(t *testing.T, n int) []byte {
	t.Helper()
	b, err := RandomBytes(n)
	if err != nil {
		t.Fatal(err)
	}
	return b
}
