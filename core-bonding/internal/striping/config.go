package striping

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
)

const (
	// PSKBytes is the required size (256 bits) of the Host<->VPS pre-shared key.
	PSKBytes = 32
	// PSKHexLen is the hex-encoded length of a 256-bit PSK.
	PSKHexLen = PSKBytes * 2

	DefaultReorderMinMs = 10
	DefaultReorderMaxMs = 30
)

// VPSRelayConfig defines the configuration schema for `duo-vps-relay`.
type VPSRelayConfig struct {
	ListenAddr   string `json:"listenAddr"`
	PSKHex       string `json:"pskHex"`
	TUNCIDR      string `json:"tunCidr"`
	MTU          int    `json:"mtu"`
	MaxClients   int    `json:"maxClients"`
	FECEnabled   bool   `json:"fecEnabled"`
	ReorderMinMs int    `json:"reorderMinMs"`
	ReorderMaxMs int    `json:"reorderMaxMs"`
}

// DefaultVPSRelayConfig returns the recommended Phase 2 defaults.
func DefaultVPSRelayConfig() VPSRelayConfig {
	return VPSRelayConfig{
		ListenAddr:   config.DefaultVPSRelayListenAddr,
		PSKHex:       "",
		TUNCIDR:      config.DefaultVPSTUNCIDR,
		MTU:          config.DefaultVPSMTU,
		MaxClients:   config.DefaultVPSMaxClients,
		FECEnabled:   config.DefaultVPSFECEnabled,
		ReorderMinMs: DefaultReorderMinMs,
		ReorderMaxMs: DefaultReorderMaxMs,
	}
}

// GeneratePSKHex creates a cryptographically random 256-bit PSK encoded as 64 lowercase hex characters.
func GeneratePSKHex() (string, error) {
	var key [PSKBytes]byte
	if _, err := rand.Read(key[:]); err != nil {
		return "", fmt.Errorf("striping: generate psk: %w", err)
	}
	return hex.EncodeToString(key[:]), nil
}

// Validate checks every field of VPSRelayConfig for safe defaults and proper formatting.
func (c VPSRelayConfig) Validate() error {
	if c.ListenAddr == "" {
		return errors.New("striping: listenAddr is required")
	}
	if _, _, err := net.SplitHostPort(c.ListenAddr); err != nil {
		return fmt.Errorf("striping: invalid listenAddr %q: %w", c.ListenAddr, err)
	}

	if len(c.PSKHex) != PSKHexLen {
		return fmt.Errorf("striping: pskHex must be %d hex chars (256-bit), got %d", PSKHexLen, len(c.PSKHex))
	}
	if _, err := hex.DecodeString(c.PSKHex); err != nil {
		return fmt.Errorf("striping: invalid pskHex: %w", err)
	}

	pfx, err := netip.ParsePrefix(c.TUNCIDR)
	if err != nil {
		return fmt.Errorf("striping: invalid tunCidr %q: %w", c.TUNCIDR, err)
	}
	if !pfx.Addr().Is4() {
		return fmt.Errorf("striping: tunCidr %q must be IPv4 for Phase 2", c.TUNCIDR)
	}

	if c.MTU < 1200 || c.MTU > 1400 {
		return fmt.Errorf("striping: mtu must be in [1200, 1400], got %d", c.MTU)
	}
	if c.MaxClients < 1 || c.MaxClients > 256 {
		return fmt.Errorf("striping: maxClients must be in [1, 256], got %d", c.MaxClients)
	}
	if c.ReorderMinMs < 0 || c.ReorderMaxMs < c.ReorderMinMs || c.ReorderMaxMs > 100 {
		return fmt.Errorf("striping: invalid reorder window [%d, %d] ms", c.ReorderMinMs, c.ReorderMaxMs)
	}
	return nil
}

// LoadVPSRelayConfig reads a JSON config file layered on top of DefaultVPSRelayConfig and validates it.
func LoadVPSRelayConfig(path string) (VPSRelayConfig, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return VPSRelayConfig{}, fmt.Errorf("striping: read config %q: %w", path, err)
	}
	cfg := DefaultVPSRelayConfig()
	if err := json.Unmarshal(raw, &cfg); err != nil {
		return VPSRelayConfig{}, fmt.Errorf("striping: parse config %q: %w", path, err)
	}
	if err := cfg.Validate(); err != nil {
		return VPSRelayConfig{}, err
	}
	return cfg, nil
}
