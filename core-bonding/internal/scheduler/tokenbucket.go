package scheduler

import (
	"math"
	"sync"
	"time"
)

// GuardConfig configures the Bufferbloat Guard (Dynamic Token Bucket).
type GuardConfig struct {
	// GoodputCapPct is the default ceiling ratio of observed peak goodput (default 0.90 = 90%, 10% headroom).
	GoodputCapPct float64
	// BloatThresholdMs triggers bufferbloat clamping when CurrentRTT - BaselineRTT >= BloatThresholdMs (default 18ms).
	BloatThresholdMs float64
	// MinRateBps prevents complete path starvation under extreme jitter (default 64 KB/s).
	MinRateBps float64
	// BurstWindowSec controls token bucket burst capacity (default 0.10s = 100ms worth of rate).
	BurstWindowSec float64
}

// DefaultGuardConfig returns the mandatory 90% goodput ceiling and 18ms (15-20ms) bloat threshold.
func DefaultGuardConfig() GuardConfig {
	return GuardConfig{
		GoodputCapPct:    0.90,
		BloatThresholdMs: 18.0,
		MinRateBps:       64 * 1024,
		BurstWindowSec:   0.10,
	}
}

// DynamicTokenBucket enforces adaptive rate limiting and Bufferbloat Guard per path
// (applied identically to Host Local Path and every Worker).
type DynamicTokenBucket struct {
	mu          sync.Mutex
	cfg         GuardConfig
	rateBps     float64
	tokens      float64
	burstBytes  float64
	lastRefill  time.Time
	bloatActive bool
}

// NewDynamicTokenBucket constructs a token bucket seeded with initialPeakBps.
func NewDynamicTokenBucket(cfg GuardConfig, initialPeakBps float64, now time.Time) *DynamicTokenBucket {
	if cfg.GoodputCapPct <= 0 || cfg.GoodputCapPct > 1.0 {
		cfg.GoodputCapPct = 0.90
	}
	if cfg.BloatThresholdMs <= 0 {
		cfg.BloatThresholdMs = 18.0
	}
	if cfg.MinRateBps <= 0 {
		cfg.MinRateBps = 64 * 1024
	}
	if cfg.BurstWindowSec <= 0 {
		cfg.BurstWindowSec = 0.10
	}
	if now.IsZero() {
		now = time.Now()
	}
	rate := math.Max(cfg.MinRateBps, initialPeakBps*cfg.GoodputCapPct)
	burst := math.Max(16*1024, rate*cfg.BurstWindowSec)
	return &DynamicTokenBucket{
		cfg:        cfg,
		rateBps:    rate,
		tokens:     burst,
		burstBytes: burst,
		lastRefill: now,
	}
}

// UpdateConfig updates tunable parameters (e.g. GoodputCapPct or BloatThresholdMs) live.
func (b *DynamicTokenBucket) UpdateConfig(cfg GuardConfig) {
	b.mu.Lock()
	if cfg.GoodputCapPct > 0 && cfg.GoodputCapPct <= 1.0 {
		b.cfg.GoodputCapPct = cfg.GoodputCapPct
	}
	if cfg.BloatThresholdMs > 0 {
		b.cfg.BloatThresholdMs = cfg.BloatThresholdMs
	}
	if cfg.MinRateBps > 0 {
		b.cfg.MinRateBps = cfg.MinRateBps
	}
	if cfg.BurstWindowSec > 0 {
		b.cfg.BurstWindowSec = cfg.BurstWindowSec
	}
	b.mu.Unlock()
}

// UpdateFromTelemetry adjusts the rate ceiling based on measured peak goodput, RTT delta, and thermal cap.
// When CurrentRTT - BaselineRTT >= BloatThresholdMs (e.g. +15..20ms), Bufferbloat Guard activates
// and clamps rate strictly to <= GoodputCapPct (default 90%) * peakGoodputBps * thermalCapPct.
func (b *DynamicTokenBucket) UpdateFromTelemetry(peakGoodputBps, baselineRTTMs, currentRTTMs, thermalCapPct float64, now time.Time) (effectiveCapBps float64, bloatActive bool) {
	b.mu.Lock()
	defer b.mu.Unlock()

	if now.IsZero() {
		now = time.Now()
	}
	b.refillLocked(now)

	if thermalCapPct <= 0 || thermalCapPct > 1.0 {
		thermalCapPct = 1.0
	}
	ceiling := math.Max(b.cfg.MinRateBps, peakGoodputBps*b.cfg.GoodputCapPct*thermalCapPct)

	rttDelta := currentRTTMs - baselineRTTMs
	if baselineRTTMs > 0 && rttDelta >= b.cfg.BloatThresholdMs {
		b.bloatActive = true
		// Clamp immediately to configured 90% goodput ceiling (or apply mild extra backoff if severe bloat > 2x threshold).
		target := ceiling
		if rttDelta >= b.cfg.BloatThresholdMs*2.5 {
			target = math.Max(b.cfg.MinRateBps, ceiling*0.85)
		}
		if b.rateBps > target || b.rateBps == 0 {
			b.rateBps = target
		} else {
			b.rateBps = target
		}
	} else {
		b.bloatActive = false
		// Never exceed configured GoodputCapPct ceiling (90% default) * thermalCapPct.
		if b.rateBps <= 0 {
			b.rateBps = ceiling
		} else if b.rateBps < ceiling {
			// Gentle recovery toward ceiling (+20% of gap per tick)
			b.rateBps = b.rateBps + (ceiling-b.rateBps)*0.25
			if b.rateBps > ceiling {
				b.rateBps = ceiling
			}
		} else if b.rateBps > ceiling {
			b.rateBps = ceiling
		}
	}

	b.burstBytes = math.Max(16*1024, b.rateBps*b.cfg.BurstWindowSec)
	if b.tokens > b.burstBytes {
		b.tokens = b.burstBytes
	}
	return b.rateBps, b.bloatActive
}

func (b *DynamicTokenBucket) refillLocked(now time.Time) {
	if now.Before(b.lastRefill) {
		return
	}
	elapsed := now.Sub(b.lastRefill).Seconds()
	b.lastRefill = now
	b.tokens += elapsed * b.rateBps
	if b.tokens > b.burstBytes {
		b.tokens = b.burstBytes
	}
}

// Allow attempts to consume n bytes immediately without blocking.
func (b *DynamicTokenBucket) Allow(n int, now time.Time) bool {
	if n <= 0 {
		return true
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if now.IsZero() {
		now = time.Now()
	}
	b.refillLocked(now)
	need := float64(n)
	if b.tokens >= need {
		b.tokens -= need
		return true
	}
	return false
}

// WaitDuration returns how long a caller must wait to send n bytes (0 if available now).
func (b *DynamicTokenBucket) WaitDuration(n int, now time.Time) time.Duration {
	if n <= 0 {
		return 0
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if now.IsZero() {
		now = time.Now()
	}
	b.refillLocked(now)
	need := float64(n)
	if b.tokens >= need {
		return 0
	}
	if b.rateBps <= 0 {
		return 100 * time.Millisecond
	}
	deficit := need - b.tokens
	return time.Duration((deficit / b.rateBps) * float64(time.Second))
}

// Reserve deducts n bytes from the bucket (allowing temporary debt like rate.Limiter.Reserve)
// and returns the exact wait duration needed to stay strictly within the configured rate ceiling
// (e.g. 90% Bufferbloat Guard cap).
func (b *DynamicTokenBucket) Reserve(n int, now time.Time) time.Duration {
	if n <= 0 {
		return 0
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if now.IsZero() {
		now = time.Now()
	}
	b.refillLocked(now)
	b.tokens -= float64(n)
	if b.tokens >= 0 {
		return 0
	}
	if b.rateBps <= 0 {
		return 100 * time.Millisecond
	}
	wait := time.Duration(((-b.tokens) / b.rateBps) * float64(time.Second))
	// Cap negative token debt so transient stalls never accumulate unbounded wait.
	maxDebt := b.burstBytes
	if -b.tokens > maxDebt {
		b.tokens = -maxDebt
	}
	return wait
}

// State returns current effective rate cap (bytes/sec) and whether Bufferbloat Guard is active.
func (b *DynamicTokenBucket) State() (rateBps float64, bloatActive bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.rateBps, b.bloatActive
}
