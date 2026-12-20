package striping

import (
	"bytes"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestWireConstants(t *testing.T) {
	if WireVersion != 2 {
		t.Fatalf("WireVersion=%d, want 2", WireVersion)
	}
	if HeaderSize != 20 {
		t.Fatalf("HeaderSize=%d, want 20", HeaderSize)
	}
	if TagSize != 16 {
		t.Fatalf("TagSize=%d, want 16", TagSize)
	}
	if TotalOverhead != 36 {
		t.Fatalf("TotalOverhead=%d, want 36", TotalOverhead)
	}
}

func TestWireFrameRoundTripAndByteLayout(t *testing.T) {
	var tag [TagSize]byte
	for i := range tag {
		tag[i] = byte(0xA0 + i)
	}
	payload := []byte("encrypted-ipv4-packet-sample")

	flagCases := []struct {
		name  string
		flags uint8
		data  []byte
	}{
		{"data", FlagData, payload},
		{"keepalive_empty", FlagKeepalive, nil},
		{"control", FlagControl, []byte{1, 2, 3, 4}},
		{"fec", FlagFEC, payload},
		{"data_and_fec", FlagData | FlagFEC, payload},
	}

	for _, tc := range flagCases {
		t.Run(tc.name, func(t *testing.T) {
			hdr := NewHeader(tc.flags, 0x0102, 0x1122334455667788, 0x0102030405060708)
			pkt, err := MarshalFrame(hdr, tag, tc.data)
			if err != nil {
				t.Fatalf("MarshalFrame failed: %v", err)
			}
			if got, want := len(pkt), TotalOverhead+len(tc.data); got != want {
				t.Fatalf("packet len=%d, want %d", got, want)
			}

			// Verify exact wire byte positions.
			if pkt[0] != 2 {
				t.Fatalf("version byte=%d, want 2", pkt[0])
			}
			if pkt[1] != tc.flags {
				t.Fatalf("flags byte=0x%02x, want 0x%02x", pkt[1], tc.flags)
			}
			if !bytes.Equal(pkt[2:4], []byte{0x01, 0x02}) {
				t.Fatalf("pathID bytes=%x, want 0102", pkt[2:4])
			}
			if !bytes.Equal(pkt[4:12], []byte{0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88}) {
				t.Fatalf("sessionID bytes=%x mismatch", pkt[4:12])
			}
			if !bytes.Equal(pkt[12:20], []byte{0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08}) {
				t.Fatalf("globalSeq bytes=%x mismatch", pkt[12:20])
			}
			if !bytes.Equal(pkt[20:36], tag[:]) {
				t.Fatalf("tag bytes mismatch")
			}

			got, err := UnmarshalFrame(pkt)
			if err != nil {
				t.Fatalf("UnmarshalFrame failed: %v", err)
			}
			if got.Header != hdr {
				t.Fatalf("header mismatch: got %+v, want %+v", got.Header, hdr)
			}
			if got.Tag != tag {
				t.Fatalf("tag mismatch")
			}
			if !bytes.Equal(got.Ciphertext, tc.data) {
				t.Fatalf("ciphertext mismatch: got %x, want %x", got.Ciphertext, tc.data)
			}
			if !got.Header.HasFlag(tc.flags) {
				t.Fatalf("HasFlag(0x%02x) returned false", tc.flags)
			}

			// Mutating original packet buffer must not corrupt decoded ciphertext.
			if len(pkt) > TotalOverhead {
				pkt[TotalOverhead] ^= 0xFF
				if bytes.Equal(got.Ciphertext, pkt[TotalOverhead:]) {
					t.Fatal("UnmarshalFrame must return an owned copy of ciphertext")
				}
			}
		})
	}
}

func TestWireFrameValidationErrors(t *testing.T) {
	if _, err := DecodeHeader(make([]byte, HeaderSize-1)); !errors.Is(err, ErrPacketTooShort) {
		t.Fatalf("expected ErrPacketTooShort for short header, got %v", err)
	}
	if _, err := UnmarshalFrame(make([]byte, TotalOverhead-1)); !errors.Is(err, ErrPacketTooShort) {
		t.Fatalf("expected ErrPacketTooShort for short frame, got %v", err)
	}

	var tag [TagSize]byte
	badVer := make([]byte, TotalOverhead)
	badVer[0] = 1
	badVer[1] = FlagData
	if _, err := UnmarshalFrame(badVer); !errors.Is(err, ErrInvalidVersion) {
		t.Fatalf("expected ErrInvalidVersion, got %v", err)
	}

	zeroFlag := make([]byte, TotalOverhead)
	zeroFlag[0] = WireVersion
	zeroFlag[1] = 0
	if _, err := UnmarshalFrame(zeroFlag); !errors.Is(err, ErrInvalidFlags) {
		t.Fatalf("expected ErrInvalidFlags for 0 flags, got %v", err)
	}

	unknownFlag := make([]byte, TotalOverhead)
	unknownFlag[0] = WireVersion
	unknownFlag[1] = FlagData | 0x80
	if _, err := UnmarshalFrame(unknownFlag); !errors.Is(err, ErrInvalidFlags) {
		t.Fatalf("expected ErrInvalidFlags for unknown bit, got %v", err)
	}

	oversized := make([]byte, MaxCiphertextSize+1)
	if _, err := MarshalFrame(NewHeader(FlagData, 0, 1, 1), tag, oversized); !errors.Is(err, ErrPayloadTooLarge) {
		t.Fatalf("expected ErrPayloadTooLarge on marshal, got %v", err)
	}
	oversizedPkt := make([]byte, TotalOverhead+MaxCiphertextSize+1)
	oversizedPkt[0] = WireVersion
	oversizedPkt[1] = FlagData
	if _, err := UnmarshalFrame(oversizedPkt); !errors.Is(err, ErrPayloadTooLarge) {
		t.Fatalf("expected ErrPayloadTooLarge on unmarshal, got %v", err)
	}

	if err := EncodeHeader(make([]byte, HeaderSize-1), NewHeader(FlagData, 0, 1, 1)); !errors.Is(err, ErrPacketTooShort) {
		t.Fatalf("expected ErrPacketTooShort on EncodeHeader, got %v", err)
	}
}

func TestVPSRelayConfigAndGenKey(t *testing.T) {
	k1, err := GeneratePSKHex()
	if err != nil {
		t.Fatalf("GeneratePSKHex #1 failed: %v", err)
	}
	k2, err := GeneratePSKHex()
	if err != nil {
		t.Fatalf("GeneratePSKHex #2 failed: %v", err)
	}
	if len(k1) != 64 || len(k2) != 64 {
		t.Fatalf("expected 64-hex-char PSK, got lengths %d and %d", len(k1), len(k2))
	}
	if k1 == k2 {
		t.Fatal("two generated PSKs must not match")
	}
	decoded, err := hex.DecodeString(k1)
	if err != nil || len(decoded) != 32 {
		t.Fatalf("PSK failed hex decode to 32 bytes: err=%v len=%d", err, len(decoded))
	}

	cfg := DefaultVPSRelayConfig()
	if cfg.ListenAddr != "0.0.0.0:19850" || cfg.TUNCIDR != "10.251.0.1/24" || cfg.MTU != 1340 || cfg.MaxClients != 8 || cfg.FECEnabled {
		t.Fatalf("unexpected defaults: %+v", cfg)
	}
	if err := cfg.Validate(); err == nil {
		t.Fatal("empty pskHex must fail validation")
	}

	cfg.PSKHex = k1
	if err := cfg.Validate(); err != nil {
		t.Fatalf("valid config failed validation: %v", err)
	}

	// Test invalid cases.
	badMTU := cfg
	badMTU.MTU = 1500
	if err := badMTU.Validate(); err == nil {
		t.Fatal("MTU=1500 must fail validation")
	}
	badCIDR := cfg
	badCIDR.TUNCIDR = "fd00::1/64"
	if err := badCIDR.Validate(); err == nil {
		t.Fatal("IPv6 tunCidr must fail validation")
	}
	badListen := cfg
	badListen.ListenAddr = "not-a-hostport"
	if err := badListen.Validate(); err == nil {
		t.Fatal("invalid listenAddr must fail validation")
	}
	badWindow := cfg
	badWindow.ReorderMinMs = 40
	badWindow.ReorderMaxMs = 20
	if err := badWindow.Validate(); err == nil {
		t.Fatal("inverted reorder window must fail validation")
	}

	// Test LoadVPSRelayConfig round-trip from disk.
	p := filepath.Join(t.TempDir(), "duo-vps-relay.json")
	raw, _ := json.MarshalIndent(map[string]any{"pskHex": k1}, "", "  ")
	if err := os.WriteFile(p, raw, 0o600); err != nil {
		t.Fatalf("write temp config: %v", err)
	}
	loaded, err := LoadVPSRelayConfig(p)
	if err != nil {
		t.Fatalf("LoadVPSRelayConfig failed: %v", err)
	}
	if loaded.ListenAddr != "0.0.0.0:19850" || loaded.MTU != 1340 || loaded.PSKHex != k1 {
		t.Fatalf("loaded config mismatch: %+v", loaded)
	}
}
