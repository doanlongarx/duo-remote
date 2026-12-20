package engine

import (
	"encoding/json"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
)

// StatusSnapshot is a Milestone 0 no-op status payload (no network/routing/Wintun logic).
type StatusSnapshot struct {
	Version        string  `json:"version"`
	FlagName       string  `json:"flagName"`
	DefaultEnabled bool    `json:"defaultEnabled"`
	Enabled        bool    `json:"enabled"`
	State          string  `json:"state"`
	GoodputCapPct  float64 `json:"goodputCapPct"`
	MTU            int     `json:"mtu"`
}

// Status returns the Milestone 0 stub status.
func Status() StatusSnapshot {
	cfg := config.Default()
	state := "disabled"
	if cfg.Enabled {
		state = "stub_ready"
	}
	return StatusSnapshot{
		Version:        cfg.Version,
		FlagName:       config.FlagEnvName,
		DefaultEnabled: config.DefaultAdaptiveBondingEnabled,
		Enabled:        cfg.Enabled,
		State:          state,
		GoodputCapPct:  cfg.GoodputCapPct,
		MTU:            cfg.MTU,
	}
}

// StatusJSON returns Status() serialized as JSON.
func StatusJSON() string {
	b, err := json.Marshal(Status())
	if err != nil {
		return `{"version":"0.1.0-m0","enabled":false,"state":"error"}`
	}
	return string(b)
}

// EmergencyOff immediately shuts down any active Milestone 1 Host/Worker tunnels and returns 0.
func EmergencyOff() int32 {
	defaultController.ShutdownAll()
	return 0
}
