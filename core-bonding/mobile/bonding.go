package bonding

import (
	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/engine"
)

// GetVersion returns the core-bonding engine version string.
func GetVersion() string {
	return config.CoreVersion
}

// IsEnabledDefault returns the compile-time default feature flag (false).
func IsEnabledDefault() bool {
	return config.DefaultAdaptiveBondingEnabled
}

// GetStatusJson returns the Milestone 0 stub status as JSON.
func GetStatusJson() string {
	return engine.StatusJSON()
}

// EmergencyOff is a Milestone 0 no-op stub returning 0.
func EmergencyOff() int {
	return int(engine.EmergencyOff())
}
