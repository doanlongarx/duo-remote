package engine

import (
	"encoding/json"
	"testing"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
)

func TestDefaultFeatureFlagIsDisabled(t *testing.T) {
	t.Setenv(config.FlagEnvName, "")
	if config.DefaultAdaptiveBondingEnabled {
		t.Fatal("DefaultAdaptiveBondingEnabled must be false")
	}
	if config.IsFlagEnabledFromEnv() {
		t.Fatal("IsFlagEnabledFromEnv must return false when unset")
	}
	snap := Status()
	if snap.Enabled || snap.State != "disabled" {
		t.Fatalf("expected disabled status, got %+v", snap)
	}
	var parsed StatusSnapshot
	if err := json.Unmarshal([]byte(StatusJSON()), &parsed); err != nil {
		t.Fatalf("invalid status json: %v", err)
	}
	if EmergencyOff() != 0 {
		t.Fatal("EmergencyOff stub must return 0")
	}
}
