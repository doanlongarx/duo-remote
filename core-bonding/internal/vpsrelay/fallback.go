package vpsrelay

import (
	"context"
	"sync"
	"time"
)

// BondingMode represents the active routing plane in the Phase 2 Fallback state machine.
type BondingMode string

const (
	ModeDirect            BondingMode = "Direct"
	ModePhase1FlowBalance BondingMode = "Phase1_FlowBalance"
	ModePhase2VPS         BondingMode = "Phase2_VPS"
)

// FallbackConfig defines health probe intervals and degrade/recovery thresholds.
// Defaults match the Phase 2 specification:
//   - Heartbeat probe every 1s
//   - Degrade if heartbeat silent > 3s OR avg RTT > 250ms OR loss > 15% for 3 consecutive cycles
//   - Promote back to Phase2_VPS after 10s of continuous healthy probes
type FallbackConfig struct {
	ProbeInterval          time.Duration
	HeartbeatTimeout       time.Duration
	MaxRTTMs               float64
	MaxLossRate            float64
	ConsecutiveBadLimit    int
	RecoveryStableDuration time.Duration
	ProbeTimeout           time.Duration
}

// DefaultFallbackConfig returns the mandatory M2.3 production thresholds.
func DefaultFallbackConfig() FallbackConfig {
	return FallbackConfig{
		ProbeInterval:          1 * time.Second,
		HeartbeatTimeout:       3 * time.Second,
		MaxRTTMs:               250.0,
		MaxLossRate:            0.15,
		ConsecutiveBadLimit:    3,
		RecoveryStableDuration: 10 * time.Second,
		ProbeTimeout:           800 * time.Millisecond,
	}
}

// ProbeSample is returned by one health-check cycle against duo-vps-relay.
type ProbeSample struct {
	OK       bool
	RTTMs    float64
	LossRate float64
}

// FallbackSnapshot captures live state-machine telemetry for UI and diagnostics.
type FallbackSnapshot struct {
	Mode              BondingMode `json:"mode"`
	Reason            string      `json:"reason"`
	VPSHealthy        bool        `json:"vpsHealthy"`
	AvgRTTMs          float64     `json:"avgRttMs"`
	LossRate          float64     `json:"lossRate"`
	ConsecutiveBad    int         `json:"consecutiveBad"`
	HealthyStreakMs   int64       `json:"healthyStreakMs"`
	LastReplyAgeMs    int64       `json:"lastReplyAgeMs"`
	FallbackCount     uint64      `json:"fallbackCount"`
	RecoveryCount     uint64      `json:"recoveryCount"`
	HasHealthyWorkers bool        `json:"hasHealthyWorkers"`
}

// FallbackHooks connects FallbackMonitor to live HostClient / packetengine / Worker pool.
type FallbackHooks struct {
	// ProbeVPS executes a single keepalive/RTT probe to duo-vps-relay.
	ProbeVPS func(ctx context.Context) ProbeSample
	// ReconnectVPS is optionally called while degraded if ProbeVPS fails and session needs re-handshake.
	ReconnectVPS func(ctx context.Context) error
	// HasHealthyWorkers reports whether Phase 1 Local Flow-Balancing still has healthy Workers/Local Path.
	HasHealthyWorkers func() bool
	// OnModeChange is invoked synchronously when transitioning between Phase2_VPS, Phase1_FlowBalance, and Direct.
	OnModeChange func(prev, next BondingMode, reason string)
}

// FallbackMonitor supervises VPS health continuously and drives seamless automatic transitions:
//
//	Phase2_VPS -> Phase1_FlowBalance (if VPS fails & healthy Workers exist; zero Wintun teardown)
//	Phase2_VPS / Phase1_FlowBalance -> Direct (if no healthy Workers or Emergency Off)
//	Phase1_FlowBalance / Direct -> Phase2_VPS (after 10s continuous healthy VPS probes)
type FallbackMonitor struct {
	cfg   FallbackConfig
	hooks FallbackHooks
	nowFn func() time.Time

	mu                sync.Mutex
	mode              BondingMode
	reason            string
	started           bool
	stopped           bool
	cancel            context.CancelFunc
	lastReplyAt       time.Time
	healthySince      time.Time
	avgRTTMs          float64
	lastLossRate      float64
	consecutiveBad    int
	fallbackCount     uint64
	recoveryCount     uint64
	hasHealthyWorkers bool
}

// NewFallbackMonitor constructs a FallbackMonitor starting in initialMode (typically ModePhase2VPS after handshake).
func NewFallbackMonitor(cfg FallbackConfig, hooks FallbackHooks, initialMode BondingMode) *FallbackMonitor {
	def := DefaultFallbackConfig()
	if cfg.ProbeInterval <= 0 {
		cfg.ProbeInterval = def.ProbeInterval
	}
	if cfg.HeartbeatTimeout <= 0 {
		cfg.HeartbeatTimeout = def.HeartbeatTimeout
	}
	if cfg.MaxRTTMs <= 0 {
		cfg.MaxRTTMs = def.MaxRTTMs
	}
	if cfg.MaxLossRate <= 0 {
		cfg.MaxLossRate = def.MaxLossRate
	}
	if cfg.ConsecutiveBadLimit <= 0 {
		cfg.ConsecutiveBadLimit = def.ConsecutiveBadLimit
	}
	if cfg.RecoveryStableDuration <= 0 {
		cfg.RecoveryStableDuration = def.RecoveryStableDuration
	}
	if cfg.ProbeTimeout <= 0 {
		cfg.ProbeTimeout = def.ProbeTimeout
	}
	if initialMode == "" {
		initialMode = ModeDirect
	}
	now := time.Now()
	return &FallbackMonitor{
		cfg:         cfg,
		hooks:       hooks,
		nowFn:       time.Now,
		mode:        initialMode,
		reason:      "initialized",
		lastReplyAt: now,
	}
}

// Start launches the periodic 1s health supervision loop.
func (m *FallbackMonitor) Start(parent context.Context) {
	m.mu.Lock()
	if m.started || m.stopped {
		m.mu.Unlock()
		return
	}
	m.started = true
	m.lastReplyAt = m.nowFn()
	ctx, cancel := context.WithCancel(parent)
	m.cancel = cancel
	interval := m.cfg.ProbeInterval
	m.mu.Unlock()

	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				m.RunProbeOnce(ctx)
			}
		}
	}()
}

// Stop halts supervision cleanly.
func (m *FallbackMonitor) Stop() {
	m.mu.Lock()
	m.stopped = true
	cancel := m.cancel
	m.cancel = nil
	m.mu.Unlock()
	if cancel != nil {
		cancel()
	}
}

// ForceDirect immediately transitions to ModeDirect (used by Emergency Off independent of Scheduler).
func (m *FallbackMonitor) ForceDirect(reason string) {
	m.Stop()
	m.mu.Lock()
	prev := m.mode
	m.mode = ModeDirect
	m.reason = reason
	m.healthySince = time.Time{}
	m.mu.Unlock()
	if prev != ModeDirect && m.hooks.OnModeChange != nil {
		m.hooks.OnModeChange(prev, ModeDirect, reason)
	}
}

// RunProbeOnce executes a single probe cycle and advances the state machine.
// Exported for deterministic testing in addition to being called by the background loop.
func (m *FallbackMonitor) RunProbeOnce(ctx context.Context) {
	if m.hooks.ProbeVPS == nil {
		return
	}
	probeCtx, cancel := context.WithTimeout(ctx, m.cfg.ProbeTimeout)
	sample := m.hooks.ProbeVPS(probeCtx)
	cancel()

	// If degraded and probe failed, attempt re-handshake (e.g. VPS process restarted with new SessionID).
	if !sample.OK && m.hooks.ReconnectVPS != nil {
		m.mu.Lock()
		curMode := m.mode
		m.mu.Unlock()
		if curMode != ModePhase2VPS {
			reCtx, reCancel := context.WithTimeout(ctx, m.cfg.ProbeTimeout)
			if err := m.hooks.ReconnectVPS(reCtx); err == nil {
				// Re-probe right away after reconnect to verify live RTT.
				pCtx, pCancel := context.WithTimeout(ctx, m.cfg.ProbeTimeout)
				sample = m.hooks.ProbeVPS(pCtx)
				pCancel()
			}
			reCancel()
		}
	}

	m.EvaluateSample(sample, m.nowFn())
}

// EvaluateSample updates health metrics and transitions state based on one ProbeSample at timestamp now.
func (m *FallbackMonitor) EvaluateSample(sample ProbeSample, now time.Time) {
	if now.IsZero() {
		now = m.nowFn()
	}

	workersOK := false
	if m.hooks.HasHealthyWorkers != nil {
		workersOK = m.hooks.HasHealthyWorkers()
	}

	var transitionPrev, transitionNext BondingMode
	var transitionReason string
	shouldNotify := false

	m.mu.Lock()
	if m.stopped {
		m.mu.Unlock()
		return
	}
	m.hasHealthyWorkers = workersOK
	m.lastLossRate = sample.LossRate

	sampleHealthy := sample.OK && sample.RTTMs <= m.cfg.MaxRTTMs && sample.LossRate <= m.cfg.MaxLossRate
	if sample.OK {
		m.lastReplyAt = now
		if m.avgRTTMs <= 0 {
			m.avgRTTMs = sample.RTTMs
		} else {
			m.avgRTTMs = m.avgRTTMs*0.5 + sample.RTTMs*0.5
		}
	}

	if sampleHealthy {
		m.consecutiveBad = 0
		if m.healthySince.IsZero() {
			m.healthySince = now
		}
	} else {
		m.consecutiveBad++
		m.healthySince = time.Time{}
	}

	silentDur := now.Sub(m.lastReplyAt)
	heartbeatLost := silentDur > m.cfg.HeartbeatTimeout
	degradedMetrics := m.consecutiveBad >= m.cfg.ConsecutiveBadLimit

	switch m.mode {
	case ModePhase2VPS:
		if heartbeatLost || degradedMetrics {
			next := ModeDirect
			reason := "vps_heartbeat_timeout"
			if !heartbeatLost {
				if sample.LossRate > m.cfg.MaxLossRate {
					reason = "vps_high_loss"
				} else if sample.RTTMs > m.cfg.MaxRTTMs {
					reason = "vps_high_rtt"
				} else {
					reason = "vps_unhealthy"
				}
			}
			if workersOK {
				next = ModePhase1FlowBalance
			}
			transitionPrev = m.mode
			transitionNext = next
			transitionReason = reason
			m.mode = next
			m.reason = reason
			m.fallbackCount++
			m.healthySince = time.Time{}
			shouldNotify = true
		}

	case ModePhase1FlowBalance, ModeDirect:
		// If currently in Phase1_FlowBalance and all workers dropped, drop safely to Direct.
		if m.mode == ModePhase1FlowBalance && !workersOK && !sampleHealthy {
			transitionPrev = m.mode
			transitionNext = ModeDirect
			transitionReason = "all_workers_lost"
			m.mode = ModeDirect
			m.reason = transitionReason
			shouldNotify = true
		} else if sampleHealthy && !m.healthySince.IsZero() && now.Sub(m.healthySince) >= m.cfg.RecoveryStableDuration {
			// VPS has been continuously healthy for >= 10s -> promote smoothly back to Phase2_VPS!
			transitionPrev = m.mode
			transitionNext = ModePhase2VPS
			transitionReason = "vps_recovered_stable"
			m.mode = ModePhase2VPS
			m.reason = transitionReason
			m.recoveryCount++
			shouldNotify = true
		}
	}
	m.mu.Unlock()

	if shouldNotify && m.hooks.OnModeChange != nil {
		m.hooks.OnModeChange(transitionPrev, transitionNext, transitionReason)
	}
}

// Mode returns the current active BondingMode.
func (m *FallbackMonitor) Mode() BondingMode {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.mode
}

// Snapshot returns a thread-safe telemetry snapshot.
func (m *FallbackMonitor) Snapshot() FallbackSnapshot {
	now := m.nowFn()
	m.mu.Lock()
	defer m.mu.Unlock()

	var streakMs int64
	if !m.healthySince.IsZero() {
		streakMs = now.Sub(m.healthySince).Milliseconds()
		if streakMs < 0 {
			streakMs = 0
		}
	}
	var replyAgeMs int64
	if !m.lastReplyAt.IsZero() {
		replyAgeMs = now.Sub(m.lastReplyAt).Milliseconds()
		if replyAgeMs < 0 {
			replyAgeMs = 0
		}
	}

	return FallbackSnapshot{
		Mode:              m.mode,
		Reason:            m.reason,
		VPSHealthy:        m.mode == ModePhase2VPS || !m.healthySince.IsZero(),
		AvgRTTMs:          m.avgRTTMs,
		LossRate:          m.lastLossRate,
		ConsecutiveBad:    m.consecutiveBad,
		HealthyStreakMs:   streakMs,
		LastReplyAgeMs:    replyAgeMs,
		FallbackCount:     m.fallbackCount,
		RecoveryCount:     m.recoveryCount,
		HasHealthyWorkers: m.hasHealthyWorkers,
	}
}
