package pairing

import (
	"errors"
	"path/filepath"
	"testing"
	"time"
)

func TestTrustStoreApprovePersistAndQRFallback(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "bonding-trust.json")

	store, err := NewTrustStore(path)
	if err != nil {
		t.Fatal(err)
	}

	// 1. 1-tap Host consent approval
	rec, err := store.ApprovePeer("and-mna-al00", "MNA-AL00", "android", "host_consent", "")
	if err != nil {
		t.Fatalf("ApprovePeer failed: %v", err)
	}
	if len(rec.SecretHex) != 64 {
		t.Fatalf("expected 64-char hex secret, got %d", len(rec.SecretHex))
	}

	// Reload from disk and confirm persistence
	reloaded, err := NewTrustStore(path)
	if err != nil {
		t.Fatal(err)
	}
	sec, err := reloaded.GetSecret("and-mna-al00")
	if err != nil || len(sec) != 32 {
		t.Fatalf("reloaded secret failed: len=%d err=%v", len(sec), err)
	}

	// 2. Fallback QR generate -> parse -> single-use redeem
	qr, err := reloaded.CreateQRFallback("192.168.1.212", 19846, "772-332-932", "Administrator", 2*time.Minute)
	if err != nil {
		t.Fatalf("CreateQRFallback failed: %v", err)
	}
	parsed, err := ParseQRURI(qr.URI)
	if err != nil {
		t.Fatalf("ParseQRURI failed: %v", err)
	}
	if parsed.HostIP != "192.168.1.212" || parsed.BondingPort != 19846 || parsed.SecretHex != qr.SecretHex {
		t.Fatalf("parsed QR mismatch: %+v", parsed)
	}

	qrPeer, err := reloaded.RedeemQR(parsed.TokenID, "and-m2105k81ac", "M2105K81AC", "android")
	if err != nil {
		t.Fatalf("RedeemQR failed: %v", err)
	}
	if qrPeer.SecretHex != qr.SecretHex {
		t.Fatal("redeemed QR secret mismatch")
	}

	// Re-using single-use QR token MUST fail
	if _, err := reloaded.RedeemQR(parsed.TokenID, "and-other", "Other", "android"); !errors.Is(err, ErrQRInvalid) {
		t.Fatalf("expected ErrQRInvalid on replay of single-use QR, got: %v", err)
	}
}
