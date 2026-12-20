package config

import "testing"

func TestFeatureFlagsDefaultOff(t *testing.T) {
	if DefaultAdaptiveBondingEnabled {
		t.Fatal("DefaultAdaptiveBondingEnabled must remain false")
	}
	if DefaultTrueBondingVPSEnabled {
		t.Fatal("DefaultTrueBondingVPSEnabled must remain false")
	}
	if FlagEnvName != "DUO_ADAPTIVE_BONDING_ENABLED" {
		t.Fatalf("unexpected FlagEnvName: %q", FlagEnvName)
	}
	if VPSFlagEnvName != "DUO_TRUE_BONDING_VPS_ENABLED" {
		t.Fatalf("unexpected VPSFlagEnvName: %q", VPSFlagEnvName)
	}

	t.Setenv(FlagEnvName, "")
	t.Setenv(VPSFlagEnvName, "")

	cfg := Default()
	if cfg.Enabled {
		t.Fatal("Default().Enabled must be false when env is unset")
	}
	if cfg.VPSEnabled {
		t.Fatal("Default().VPSEnabled must be false when env is unset")
	}
}

func TestIsVPSFlagEnabledFromEnv(t *testing.T) {
	cases := []struct {
		val  string
		want bool
	}{
		{"", false},
		{"0", false},
		{"false", false},
		{"no", false},
		{"1", true},
		{"true", true},
		{"TRUE", true},
		{"yes", true},
	}

	for _, tc := range cases {
		t.Setenv(VPSFlagEnvName, tc.val)
		if got := IsVPSFlagEnabledFromEnv(); got != tc.want {
			t.Fatalf("VPSFlagEnvName=%q: got %v, want %v", tc.val, got, tc.want)
		}
	}
}
