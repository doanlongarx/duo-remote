package config

import (
	"os"
	"strings"
)

const (
	// FlagEnvName is the environment toggle guarding DUO Adaptive Bonding.
	FlagEnvName = "DUO_ADAPTIVE_BONDING_ENABLED"

	// DefaultAdaptiveBondingEnabled MUST remain false until Phase 1 passes acceptance.
	DefaultAdaptiveBondingEnabled = false

	// CoreVersion tracks the core-bonding engine milestone version.
	CoreVersion = "0.4.0-m3"

	// Default tunable parameters for Adaptive Bonding.
	DefaultGoodputCapPct       = 0.90
	DefaultBloatThresholdMs    = 18
	DefaultMTU                 = 1380
	MinMTU                     = 1350
	MaxMTU                     = 1400
	DefaultSchedulerIntervalMs = 750
)

// Config holds immutable runtime settings for the bonding core.
type Config struct {
	Enabled          bool    `json:"enabled"`
	Version          string  `json:"version"`
	GoodputCapPct    float64 `json:"goodputCapPct"`
	BloatThresholdMs int     `json:"bloatThresholdMs"`
	MTU              int     `json:"mtu"`
}

// Default returns the default disabled configuration.
func Default() Config {
	return Config{
		Enabled:          IsFlagEnabledFromEnv(),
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
