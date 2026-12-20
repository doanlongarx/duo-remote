package config

import (
	"os"
	"strings"
)

const (
	// FlagEnvName is the environment toggle guarding DUO Adaptive Bonding (Phase 1).
	FlagEnvName = "DUO_ADAPTIVE_BONDING_ENABLED"

	// DefaultAdaptiveBondingEnabled MUST remain false until Phase 1 passes acceptance.
	DefaultAdaptiveBondingEnabled = false

	// VPSFlagEnvName is the independent environment toggle guarding Phase 2 True Bonding via VPS.
	VPSFlagEnvName = "DUO_TRUE_BONDING_VPS_ENABLED"

	// DefaultTrueBondingVPSEnabled MUST remain false until Phase 2 passes acceptance.
	DefaultTrueBondingVPSEnabled = false

	// CoreVersion tracks the core-bonding engine milestone version.
	CoreVersion = "0.5.0-m2.1"

	// Default tunable parameters for Adaptive Bonding (Phase 1).
	DefaultGoodputCapPct       = 0.90
	DefaultBloatThresholdMs    = 18
	DefaultMTU                 = 1380
	MinMTU                     = 1350
	MaxMTU                     = 1400
	DefaultSchedulerIntervalMs = 750

	// Default tunable parameters for True Bonding via VPS (Phase 2).
	DefaultVPSRelayPort       = 19850
	DefaultVPSRelayListenAddr = "0.0.0.0:19850"
	DefaultVPSTUNCIDR         = "10.251.0.1/24"
	DefaultVPSMTU             = 1340
	DefaultVPSMaxClients      = 8
	DefaultVPSFECEnabled      = false
)

// Config holds immutable runtime settings for the bonding core.
type Config struct {
	Enabled          bool    `json:"enabled"`
	VPSEnabled       bool    `json:"vpsEnabled"`
	Version          string  `json:"version"`
	GoodputCapPct    float64 `json:"goodputCapPct"`
	BloatThresholdMs int     `json:"bloatThresholdMs"`
	MTU              int     `json:"mtu"`
}

// Default returns the default disabled configuration.
func Default() Config {
	return Config{
		Enabled:          IsFlagEnabledFromEnv(),
		VPSEnabled:       IsVPSFlagEnabledFromEnv(),
		Version:          CoreVersion,
		GoodputCapPct:    DefaultGoodputCapPct,
		BloatThresholdMs: DefaultBloatThresholdMs,
		MTU:              DefaultMTU,
	}
}

// IsFlagEnabledFromEnv reads DUO_ADAPTIVE_BONDING_ENABLED; defaults to false.
func IsFlagEnabledFromEnv() bool {
	val := strings.TrimSpace(strings.ToLower(os.Getenv(FlagEnvName)))
	return val == "1" || val == "true" || val == "yes"
}

// IsVPSFlagEnabledFromEnv reads DUO_TRUE_BONDING_VPS_ENABLED; defaults to false.
func IsVPSFlagEnabledFromEnv() bool {
	val := strings.TrimSpace(strings.ToLower(os.Getenv(VPSFlagEnvName)))
	return val == "1" || val == "true" || val == "yes"
}
