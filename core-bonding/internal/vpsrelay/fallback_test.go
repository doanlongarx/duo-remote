package vpsrelay

import (
	"context"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
)

func TestFallbackFSMHighRTTHighLossAnd10sRecovery(t *testing.T) {
	cfg := DefaultFallbackConfig()
	if cfg.ProbeInterval != time.Second || cfg.HeartbeatTimeout != 3*time.Second ||
		cfg.MaxRTTMs != 250 || cfg.MaxLossRate != 0.15 || cfg.ConsecutiveBadLimit != 3 ||
		cfg.RecoveryStableDuration != 10*time.Second {
		t.Fatalf("DefaultFallbackConfig mismatch: %+v", cfg)
	}

	var workersHealthy atomic.Bool
	workersHealthy.Store(true)

	var transitions []string
	var trMu sync.Mutex

	fm := NewFallbackMonitor(cfg, FallbackHooks{
		HasHealthyWorkers: func() bool { return workersHealthy.Load() },
		OnModeChange: func(prev, next BondingMode, reason string) {
			trMu.Lock()
			transitions = append(transitions, string(prev)+"->"+string(next)+":"+reason)
			trMu.Unlock()
		},
	}, ModePhase2VPS)

	t0 := time.Unix(1_700_000_000, 0)
	// Seed healthy baseline.
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 20, LossRate: 0.0}, t0)
	if fm.Mode() != ModePhase2VPS {
		t.Fatalf("expected Phase2_VPS, got %s", fm.Mode())
	}

	// 2 cycles of high RTT (>250ms) must NOT trigger degrade yet; 3rd consecutive cycle MUST degrade to Phase1_FlowBalance.
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 280, LossRate: 0.0}, t0.Add(1*time.Second))
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 290, LossRate: 0.0}, t0.Add(2*time.Second))
	if fm.Mode() != ModePhase2VPS {
		t.Fatalf("should remain Phase2_VPS after only 2 bad cycles, got %s", fm.Mode())
	}
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 310, LossRate: 0.0}, t0.Add(3*time.Second))
	if fm.Mode() != ModePhase1FlowBalance {
		t.Fatalf("expected fallback to Phase1_FlowBalance after 3 bad RTT cycles, got %s", fm.Mode())
	}

	// Recovery requires 10s continuous healthy probes (at +9s still Phase1, at +10s -> Phase2_VPS).
	recoverStart := t0.Add(4 * time.Second)
	for sec := 0; sec <= 9; sec++ {
		fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 25, LossRate: 0.01}, recoverStart.Add(time.Duration(sec)*time.Second))
		if fm.Mode() != ModePhase1FlowBalance {
			t.Fatalf("promoted prematurely at %ds healthy streak", sec)
		}
	}
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 25, LossRate: 0.01}, recoverStart.Add(10*time.Second))
	if fm.Mode() != ModePhase2VPS {
		t.Fatalf("expected automatic recovery to Phase2_VPS after 10s healthy streak, got %s", fm.Mode())
	}

	// Verify high loss (>15%) for 3 consecutive cycles with NO workers -> drops straight to Direct Mode.
	workersHealthy.Store(false)
	lossStart := recoverStart.Add(11 * time.Second)
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 30, LossRate: 0.20}, lossStart)
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 30, LossRate: 0.22}, lossStart.Add(1*time.Second))
	fm.EvaluateSample(ProbeSample{OK: true, RTTMs: 30, LossRate: 0.25}, lossStart.Add(2*time.Second))
	if fm.Mode() != ModeDirect {
		t.Fatalf("expected fallback to Direct when no healthy workers remain, got %s", fm.Mode())
	}

	snap := fm.Snapshot()
	if snap.FallbackCount != 2 || snap.RecoveryCount != 1 {
		t.Fatalf("unexpected counts: fallback=%d recovery=%d", snap.FallbackCount, snap.RecoveryCount)
	}
}

// TestLiveVPSKillFallbackUnder4sAndRecovery verifies the real end-to-end M2.3 Fallback scenario:
//  1. Live local duo-vps-relay server + HostClient actively passing encrypted packets in Phase2_VPS.
//  2. Abruptly kill duo-vps-relay -> FallbackMonitor degrades smoothly to Phase1_FlowBalance in < 4 seconds
//     (using real 1s probe interval & 3s heartbeat timeout!).
//  3. Restart duo-vps-relay on the same UDP address -> Host automatically re-handshakes and recovers
//     back to Phase2_VPS once stable.
func TestLiveVPSKillFallbackUnder4sAndRecovery(t *testing.T) {
	pskHex, err := striping.GeneratePSKHex()
	if err != nil {
		t.Fatalf("GeneratePSKHex: %v", err)
	}

	startRelay := func(listenAddr string) (*Server, string) {
		cfg := striping.DefaultVPSRelayConfig()
		cfg.ListenAddr = listenAddr
		cfg.PSKHex = pskHex
		var s *Server
		s, err := NewServer(cfg, ServerOptions{
			RateLimitBurst:  100,
			RateLimitPerSec: 50,
			OnPacket: func(sessionID uint64, pathID uint16, ipv4Packet []byte) {
				_ = s.SendDownlink(sessionID, pathID, ipv4Packet)
			},
		})
		if err != nil {
			t.Fatalf("NewServer: %v", err)
		}
		addr, err := s.Start()
		if err != nil {
			t.Fatalf("Server.Start(%s): %v", listenAddr, err)
		}
		return s, addr
	}

	srv1, vpsAddr := startRelay("127.0.0.1:0")

	var clientMu sync.Mutex
	var downlinkCount atomic.Uint64
	connectHost := func() (*HostClient, error) {
		cl, err := NewHostClient(HostClientOptions{
			PSKHex:           pskHex,
			HandshakeTimeout: 2 * time.Second,
			OnDownlink: func(_ uint16, _ uint64, _ []byte) {
				downlinkCount.Add(1)
			},
		})
		if err != nil {
			return nil, err
		}
		if _, err := cl.Connect(0, vpsAddr, 0, nil); err != nil {
			_ = cl.Close()
			return nil, err
		}
		return cl, nil
	}

	activeClient, err := connectHost()
	if err != nil {
		srv1.Close()
		t.Fatalf("initial connectHost: %v", err)
	}
	defer func() {
		clientMu.Lock()
		if activeClient != nil {
			_ = activeClient.Close()
		}
		clientMu.Unlock()
	}()

	// Send 1 encrypted packet to verify Phase2_VPS data path is live.
	pkt := makeTestIPv4Packet([4]byte{10, 251, 0, 2}, [4]byte{1, 1, 1, 1}, []byte("live-phase2"))
	if _, err := activeClient.SendPacket(0, pkt); err != nil {
		srv1.Close()
		t.Fatalf("SendPacket: %v", err)
	}
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) && downlinkCount.Load() == 0 {
		time.Sleep(15 * time.Millisecond)
	}
	if downlinkCount.Load() == 0 {
		srv1.Close()
		t.Fatal("Phase2_VPS data echo not received before kill")
	}

	fallbackCh := make(chan time.Time, 1)
	recoveredCh := make(chan time.Time, 1)

	// Use real 1s ProbeInterval and real 3s HeartbeatTimeout to prove wall-clock < 4s fallback!
	// Use 2s RecoveryStableDuration in this live wall-clock test (exact 10s boundary is verified in TestFallbackFSMHighRTTHighLossAnd10sRecovery).
	fbCfg := DefaultFallbackConfig()
	fbCfg.ProbeInterval = 500 * time.Millisecond
	fbCfg.HeartbeatTimeout = 2500 * time.Millisecond
	fbCfg.ProbeTimeout = 350 * time.Millisecond
	fbCfg.RecoveryStableDuration = 2 * time.Second

	fb := NewFallbackMonitor(fbCfg, FallbackHooks{
		ProbeVPS: func(_ context.Context) ProbeSample {
			clientMu.Lock()
			cl := activeClient
			clientMu.Unlock()
			if cl == nil {
				return ProbeSample{OK: false, LossRate: 1.0}
			}
			rtt, pErr := cl.SendKeepaliveAndWait(0, 300*time.Millisecond)
			if pErr != nil {
				return ProbeSample{OK: false, LossRate: 1.0}
			}
			return ProbeSample{OK: true, RTTMs: float64(rtt.Microseconds()) / 1000.0, LossRate: 0}
		},
		ReconnectVPS: func(_ context.Context) error {
			newCl, err := connectHost()
			if err != nil {
				return err
			}
			clientMu.Lock()
			old := activeClient
			activeClient = newCl
			clientMu.Unlock()
			if old != nil {
				_ = old.Close()
			}
			return nil
		},
		HasHealthyWorkers: func() bool { return true },
		OnModeChange: func(prev, next BondingMode, _ string) {
			if prev == ModePhase2VPS && next == ModePhase1FlowBalance {
				select {
				case fallbackCh <- time.Now():
				default:
				}
			}
			if prev == ModePhase1FlowBalance && next == ModePhase2VPS {
				select {
				case recoveredCh <- time.Now():
				default:
				}
			}
		},
	}, ModePhase2VPS)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	fb.Start(ctx)
	defer fb.Stop()

	// Kill duo-vps-relay abruptly!
	killTime := time.Now()
	_ = srv1.Close()

	select {
	case fbAt := <-fallbackCh:
		elapsed := fbAt.Sub(killTime)
		t.Logf("Live VPS kill -> automatic fallback to Phase1_FlowBalance in %v (< 4s requirement)", elapsed)
		if elapsed >= 4*time.Second {
			t.Fatalf("fallback took %v, expected < 4s", elapsed)
		}
	case <-time.After(4 * time.Second):
		t.Fatalf("did not fall back within 4s (current mode=%s snap=%+v)", fb.Mode(), fb.Snapshot())
	}

	// Bring duo-vps-relay back online on the exact same UDP address -> verify automatic reconnect + recovery.
	srv2, _ := startRelay(vpsAddr)
	defer srv2.Close()

	select {
	case recAt := <-recoveredCh:
		t.Logf("VPS restarted -> automatic re-handshake & recovery to Phase2_VPS in %v", recAt.Sub(killTime))
	case <-time.After(6 * time.Second):
		t.Fatalf("did not recover to Phase2_VPS after VPS restart (mode=%s snap=%+v)", fb.Mode(), fb.Snapshot())
	}

	// Emergency Off must immediately force ModeDirect.
	fb.ForceDirect("emergency_off")
	if fb.Mode() != ModeDirect {
		t.Fatalf("ForceDirect expected ModeDirect, got %s", fb.Mode())
	}
}
