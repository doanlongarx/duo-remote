package scheduler

import (
	"context"
	"io"
	"math"
	"net"
	"time"
)

// PathKind distinguishes Host's direct Local Paths from paired Workers.
type PathKind string

const (
	PathLocal  PathKind = "local"
	PathWorker PathKind = "worker"
)

// PathMetrics tracks live WAN_i, Link_i, RTT, Loss, Thermal, DataCap, and Bufferbloat telemetry
// uniformly for BOTH Host Local Paths and paired Workers.
type PathMetrics struct {
	PathID          string   `json:"pathId"`
	Kind            PathKind `json:"kind"`
	DisplayName     string   `json:"displayName"`
	Transport       string   `json:"transport"`
	Active          bool     `json:"active"`
	ExcludedReason  string   `json:"excludedReason,omitempty"`
	WANBytesPerSec  float64  `json:"wanBytesPerSec"`  // WAN_i (bytes/sec)
	LinkBytesPerSec float64  `json:"linkBytesPerSec"` // Link_i (bytes/sec)
	PeakGoodputBps  float64  `json:"peakGoodputBps"`  // Observed peak goodput (bytes/sec)
	BaselineRTTMs   float64  `json:"baselineRttMs"`   // Minimum / baseline RTT (ms)
	CurrentRTTMs    float64  `json:"currentRttMs"`    // Smoothed live RTT (ms)
	LossRate        float64  `json:"lossRate"`        // Packet/stream loss in [0.0, 0.99]
	ThermalCapPct   float64  `json:"thermalCapPct"`   // 1.0 normal, 0.50-0.60 when Android thermal throttled
	DataCapReached  bool     `json:"dataCapReached"`  // True when Cellular Data Cap exceeded
	Weight          float64  `json:"weight"`          // w_i = min(WAN_i, Link_i) * (1 - loss_i) * (1 / RTT_i)
	EffectiveCapBps float64  `json:"effectiveCapBps"` // Current DynamicTokenBucket ceiling (bytes/sec)
	BloatActive     bool     `json:"bloatActive"`     // True when CurrentRTTMs - BaselineRTTMs >= BloatThresholdMs
	LastUpdatedMs   int64    `json:"lastUpdatedMs"`
}

// ComputeWeight calculates:
//
//	w_i = min(WAN_i, Link_i) * (1 - loss_i) * (1 / RTT_i) * thermalCap_i
//
// Floors RTT at 1ms and clamps loss to [0, 0.99] to prevent division-by-zero or negative weights.
func ComputeWeight(m PathMetrics) float64 {
	if !m.Active || m.DataCapReached {
		return 0
	}
	bottleneck := math.Min(m.WANBytesPerSec, m.LinkBytesPerSec)
	if bottleneck <= 0 {
		return 0
	}
	loss := clamp(m.LossRate, 0.0, 0.99)
	rtt := m.CurrentRTTMs
	if rtt < 1.0 {
		rtt = 1.0
	}
	thermal := m.ThermalCapPct
	if thermal <= 0 {
		thermal = 1.0
	}
	if thermal > 1.0 {
		thermal = 1.0
	}
	return bottleneck * (1.0 - loss) * (1.0 / rtt) * thermal
}

func clamp(v, lo, hi float64) float64 {
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

// ProbeResult captures a short initial pairing probe for RTT and goodput estimation.
type ProbeResult struct {
	RTTMs          float64 `json:"rttMs"`
	GoodputBps     float64 `json:"goodputBps"`
	MeasuredBytes  int64   `json:"measuredBytes"`
	ElapsedMs      int64   `json:"elapsedMs"`
}

// ProbeTCPHandshakeRTT runs a lightweight short TCP connect RTT probe (no heavy download)
// usable for both Local Path and Worker WAN/Link initial measurement.
func ProbeTCPHandshakeRTT(ctx context.Context, dial func(context.Context, string) (net.Conn, error), addr string, samples int) (float64, error) {
	if samples <= 0 {
		samples = 3
	}
	bestMs := math.MaxFloat64
	var lastErr error
	for i := 0; i < samples; i++ {
		t0 := time.Now()
		c, err := dial(ctx, addr)
		if err != nil {
			lastErr = err
			continue
		}
		elapsed := float64(time.Since(t0).Microseconds()) / 1000.0
		_ = c.Close()
		if elapsed < bestMs {
			bestMs = elapsed
		}
	}
	if bestMs == math.MaxFloat64 {
		return 0, lastErr
	}
	if bestMs < 0.5 {
		bestMs = 0.5
	}
	return bestMs, nil
}

// ProbeStreamGoodput measures a short burst transfer (e.g. 256 KB–1 MB) over a connected stream
// to seed initial Link_i or WAN_i before continuous goodput EWMA takes over.
func ProbeStreamGoodput(r io.Reader, maxBytes int64) (ProbeResult, error) {
	if maxBytes <= 0 {
		maxBytes = 512 * 1024
	}
	start := time.Now()
	n, err := io.CopyN(io.Discard, r, maxBytes)
	elapsed := time.Since(start)
	if err != nil && err != io.EOF {
		return ProbeResult{}, err
	}
	sec := elapsed.Seconds()
	if sec < 0.001 {
		sec = 0.001
	}
	return ProbeResult{
		GoodputBps:    float64(n) / sec,
		MeasuredBytes: n,
		ElapsedMs:     elapsed.Milliseconds(),
	}, nil
}
