package engine

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"strings"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/vpsrelay"
)

// VPSTrueBondingOptions configures Phase 2 True Bonding via VPS on Host.
type VPSTrueBondingOptions struct {
	VPSAddr         string   `json:"vpsAddr"`         // e.g. "203.0.113.10:19850"
	PSKHex          string   `json:"pskHex"`          // 64-hex 256-bit PSK
	WorkerNextHops  []string `json:"workerNextHops"`  // Optional Worker Raw UDP Forwarder LAN endpoints
	AllowWhenFlagOff bool    `json:"allowWhenFlagOff"`
}

// WorkerVPSForwarderOptions configures the Zero-Trust Raw UDP Forwarder on a Worker device.
type WorkerVPSForwarderOptions struct {
	VPSAddr        string `json:"vpsAddr"`
	AllowedHostIP  string `json:"allowedHostIp"`
	LANListenAddr  string `json:"lanListenAddr"`
	LANIfIndex     int    `json:"lanIfIndex"`
	WANIfIndex     int    `json:"wanIfIndex"`
	AllowWhenFlagOff bool `json:"allowWhenFlagOff"`
}

// VPSBondingStatus is the JSON telemetry snapshot consumed by Windows & Android UI.
type VPSBondingStatus struct {
	FlagName               string                  `json:"flagName"`
	DefaultEnabled         bool                    `json:"defaultEnabled"`
	Enabled                bool                    `json:"enabled"`
	Mode                   vpsrelay.BondingMode    `json:"mode"`
	Reason                 string                  `json:"reason"`
	VPSAddr                string                  `json:"vpsAddr,omitempty"`
	VPSHostIP              string                  `json:"vpsHostIp,omitempty"`
	SessionID              uint64                  `json:"sessionId,omitempty"`
	VPSHealthy             bool                    `json:"vpsHealthy"`
	AvgRTTMs               float64                 `json:"avgRttMs"`
	LossRate               float64                 `json:"lossRate"`
	FallbackCount          uint64                  `json:"fallbackCount"`
	RecoveryCount          uint64                  `json:"recoveryCount"`
	HasHealthyWorkers      bool                    `json:"hasHealthyWorkers"`
	ReorderHoldMs          float64                 `json:"reorderHoldMs"`
	ReorderInOrder         uint64                  `json:"reorderInOrder"`
	ReorderReordered       uint64                  `json:"reorderReordered"`
	ReorderSkipped         uint64                  `json:"reorderSkipped"`
	WorkerForwarderRunning bool                    `json:"workerForwarderRunning"`
	WorkerForwarderLanAddr string                  `json:"workerForwarderLanAddr,omitempty"`
	WorkerForwarderTarget  string                  `json:"workerForwarderTarget,omitempty"`
	WorkerForwarderStats   vpsrelay.ForwarderStats `json:"workerForwarderStats,omitempty"`
}

func resolveVPSHostIPv4(vpsAddr string) (string, error) {
	host, _, err := net.SplitHostPort(strings.TrimSpace(vpsAddr))
	if err != nil {
		return "", fmt.Errorf("invalid vpsAddr %q: %w", vpsAddr, err)
	}
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			return ip4.String(), nil
		}
		return "", fmt.Errorf("VPS address %q must resolve to IPv4 for Phase 2", host)
	}
	ips, err := net.LookupIP(host)
	if err != nil {
		return "", fmt.Errorf("resolve VPS host %q: %w", host, err)
	}
	for _, ip := range ips {
		if ip4 := ip.To4(); ip4 != nil {
			return ip4.String(), nil
		}
	}
	return "", fmt.Errorf("no IPv4 address found for VPS host %q", host)
}

// StartVPSTrueBonding enables Phase 2 True Bonding via VPS on Host:
//   - Guards strictly on DUO_TRUE_BONDING_VPS_ENABLED unless AllowWhenFlagOff is explicitly set by runtime toggle.
//   - Installs dynamic /32 route bypass for VPS_IP on Windows Wintun (persisted to route-backup.json so Watchdog & Emergency Off clean it up).
//   - Connects HostClient via primary physical NIC (Windows IP_UNICAST_IF or Android HostSocketProtector protect()+bindSocket()).
//   - Attaches live packetengine fast-path and starts the 1s FallbackMonitor (Phase2_VPS <-> Phase1_FlowBalance <-> Direct).
func (c *Controller) StartVPSTrueBonding(opts VPSTrueBondingOptions) (VPSBondingStatus, error) {
	if !opts.AllowWhenFlagOff && !config.IsVPSFlagEnabledFromEnv() {
		return c.GetVPSStatus(), errors.New("DUO_TRUE_BONDING_VPS_ENABLED is false")
	}
	vpsIP, err := resolveVPSHostIPv4(opts.VPSAddr)
	if err != nil {
		return c.GetVPSStatus(), err
	}

	c.StopVPSTrueBonding()

	// Step 1: If Windows Wintun is already active, install /32 bypass route for VPS_IP BEFORE dialing VPS
	// so handshake/data UDP packets never loop into Wintun and Watchdog always cleans it up on crash/Emergency Off.
	c.tunMu.Lock()
	rm := c.winRouteMgr
	statePath := c.winRouteStatePath
	c.tunMu.Unlock()
	if rm != nil && statePath != "" {
		if _, err := rm.AddDynamicBypassIP(statePath, vpsIP, "bypass_vps"); err != nil {
			return c.GetVPSStatus(), fmt.Errorf("install VPS /32 bypass route: %w", err)
		}
	}

	// Pick primary physical NIC index (Windows) or Android HostSocketProtector.
	primaryIfIdx := 0
	if locals, err := c.RefreshHostInterfaces(); err == nil && len(locals) > 0 {
		primaryIfIdx = locals[0].Index
		for _, p := range locals {
			if p.Gateway != "" {
				primaryIfIdx = p.Index
				break
			}
		}
	}
	c.mu.Lock()
	hostProtector := c.hostDirectFdBinder
	c.mu.Unlock()

	client, err := vpsrelay.NewHostClient(vpsrelay.HostClientOptions{
		PSKHex:           strings.TrimSpace(opts.PSKHex),
		HandshakeTimeout: 4 * time.Second,
		OnDownlink: func(_ uint16, _ uint64, ipv4Packet []byte) {
			c.tunMu.Lock()
			eng := c.packetEngine
			c.tunMu.Unlock()
			if eng != nil {
				eng.InjectVPSDownlink(ipv4Packet)
			}
		},
	})
	if err != nil {
		if rm != nil && statePath != "" {
			_, _ = rm.RemoveDynamicBypassIP(statePath, vpsIP)
		}
		return c.GetVPSStatus(), err
	}

	if _, err := client.Connect(0, opts.VPSAddr, primaryIfIdx, hostProtector); err != nil {
		_ = client.Close()
		if rm != nil && statePath != "" {
			_, _ = rm.RemoveDynamicBypassIP(statePath, vpsIP)
		}
		return c.GetVPSStatus(), fmt.Errorf("VPS handshake failed: %w", err)
	}

	// Seed Path 0 (Host Local Path) into StripingScheduler.
	client.SetPathMetrics(striping.StripingPathMetrics{
		PathID:          0,
		DisplayName:     "Host-Local-Path",
		Active:          true,
		WANBytesPerSec:  50 * 1_000_000 / 8,
		LinkBytesPerSec: 1_000_000_000 / 8,
		BaselineRTTMs:   20,
		CurrentRTTMs:    20,
		ThermalCapPct:   1.0,
	})

	// Attach any paired Worker Zero-Trust Raw UDP Forwarders as Path 1..N.
	for idx, hop := range opts.WorkerNextHops {
		hop = strings.TrimSpace(hop)
		if hop == "" {
			continue
		}
		pid := uint16(idx + 1)
		if addErr := client.AddPath(pid, hop, primaryIfIdx, hostProtector); addErr == nil {
			client.SetPathMetrics(striping.StripingPathMetrics{
				PathID:          pid,
				DisplayName:     fmt.Sprintf("Worker-Forwarder-%d", pid),
				Active:          true,
				WANBytesPerSec:  30 * 1_000_000 / 8,
				LinkBytesPerSec: 300 * 1_000_000 / 8,
				BaselineRTTMs:   35,
				CurrentRTTMs:    35,
				ThermalCapPct:   1.0,
			})
		}
	}

	client.StartKeepalives(vpsrelay.DefaultKeepaliveInterval)

	// Activate live packetengine fast-path for Phase2_VPS.
	attachFastPath := func(active bool) {
		c.tunMu.Lock()
		eng := c.packetEngine
		c.tunMu.Unlock()
		if eng == nil {
			return
		}
		if !active {
			eng.SetVPSSendFunc(nil)
			return
		}
		eng.SetVPSSendFunc(func(rawIPv4 []byte) bool {
			c.vpsMu.Lock()
			cl := c.vpsClient
			fb := c.vpsFallback
			c.vpsMu.Unlock()
			if cl == nil || fb == nil || fb.Mode() != vpsrelay.ModePhase2VPS {
				return false
			}
			_, _, sendErr := cl.SendPacketStriped(rawIPv4)
			return sendErr == nil
		})
	}

	ctx, cancel := context.WithCancel(context.Background())
	fb := vpsrelay.NewFallbackMonitor(vpsrelay.DefaultFallbackConfig(), vpsrelay.FallbackHooks{
		ProbeVPS: func(probeCtx context.Context) vpsrelay.ProbeSample {
			c.vpsMu.Lock()
			cl := c.vpsClient
			c.vpsMu.Unlock()
			if cl == nil {
				return vpsrelay.ProbeSample{OK: false, LossRate: 1.0}
			}
			timeout := 800 * time.Millisecond
			if dl, ok := probeCtx.Deadline(); ok {
				if rem := time.Until(dl); rem > 0 && rem < timeout {
					timeout = rem
				}
			}
			rtt, pErr := cl.SendKeepaliveAndWait(0, timeout)
			if pErr != nil {
				return vpsrelay.ProbeSample{OK: false, LossRate: 1.0}
			}
			return vpsrelay.ProbeSample{
				OK:       true,
				RTTMs:    float64(rtt.Microseconds()) / 1000.0,
				LossRate: 0.0,
			}
		},
		ReconnectVPS: func(_ context.Context) error {
			c.vpsMu.Lock()
			addr := c.vpsAddr
			psk := c.vpsPSKHex
			oldClient := c.vpsClient
			c.vpsMu.Unlock()
			if addr == "" || psk == "" {
				return errors.New("missing VPS config")
			}
			newCl, nErr := vpsrelay.NewHostClient(vpsrelay.HostClientOptions{
				PSKHex:           psk,
				HandshakeTimeout: 2 * time.Second,
				OnDownlink: func(_ uint16, _ uint64, ipv4Packet []byte) {
					c.tunMu.Lock()
					eng := c.packetEngine
					c.tunMu.Unlock()
					if eng != nil {
						eng.InjectVPSDownlink(ipv4Packet)
					}
				},
			})
			if nErr != nil {
				return nErr
			}
			if _, cErr := newCl.Connect(0, addr, primaryIfIdx, hostProtector); cErr != nil {
				_ = newCl.Close()
				return cErr
			}
			newCl.SetPathMetrics(striping.StripingPathMetrics{
				PathID:          0,
				DisplayName:     "Host-Local-Path",
				Active:          true,
				WANBytesPerSec:  50 * 1_000_000 / 8,
				LinkBytesPerSec: 1_000_000_000 / 8,
				BaselineRTTMs:   20,
				CurrentRTTMs:    20,
				ThermalCapPct:   1.0,
			})
			newCl.StartKeepalives(vpsrelay.DefaultKeepaliveInterval)
			c.vpsMu.Lock()
			c.vpsClient = newCl
			c.vpsMu.Unlock()
			if oldClient != nil {
				_ = oldClient.Close()
			}
			return nil
		},
		HasHealthyWorkers: func() bool {
			c.mu.Lock()
			hs := c.hostServer
			c.mu.Unlock()
			if hs != nil && len(hs.ListWorkerIDs()) > 0 {
				return true
			}
			// Also check if Phase 1 packetEngine is active with healthy paths.
			c.tunMu.Lock()
			hasEng := c.packetEngine != nil
			c.tunMu.Unlock()
			return hasEng && len(c.ifMgr.Snapshot()) > 0
		},
		OnModeChange: func(_ vpsrelay.BondingMode, next vpsrelay.BondingMode, _ string) {
			// Seamless in-engine handoff: Phase2_VPS activates fast-path, Phase1_FlowBalance disables fast-path
			// WITHOUT tearing down Wintun or dropping OS connectivity!
			attachFastPath(next == vpsrelay.ModePhase2VPS)
		},
	}, vpsrelay.ModePhase2VPS)

	c.vpsMu.Lock()
	c.vpsClient = client
	c.vpsFallback = fb
	c.vpsCancel = cancel
	c.vpsAddr = opts.VPSAddr
	c.vpsHostIP = vpsIP
	c.vpsPSKHex = strings.TrimSpace(opts.PSKHex)
	c.vpsMu.Unlock()

	attachFastPath(true)
	fb.Start(ctx)

	return c.GetVPSStatus(), nil
}

// StopVPSTrueBonding cleanly disables Phase 2 VPS mode, returns packetengine to Phase 1/Direct,
// and removes the dynamic /32 VPS bypass route without disrupting Wintun or native DHCP routes.
func (c *Controller) StopVPSTrueBonding() {
	c.tunMu.Lock()
	eng := c.packetEngine
	rm := c.winRouteMgr
	statePath := c.winRouteStatePath
	c.tunMu.Unlock()
	if eng != nil {
		eng.SetVPSSendFunc(nil)
	}

	c.vpsMu.Lock()
	fb := c.vpsFallback
	cancel := c.vpsCancel
	cl := c.vpsClient
	vpsIP := c.vpsHostIP
	c.vpsFallback = nil
	c.vpsCancel = nil
	c.vpsClient = nil
	c.vpsAddr = ""
	c.vpsHostIP = ""
	c.vpsPSKHex = ""
	c.vpsMu.Unlock()

	if fb != nil {
		fb.Stop()
	}
	if cancel != nil {
		cancel()
	}
	if cl != nil {
		_ = cl.Close()
	}
	if rm != nil && statePath != "" && vpsIP != "" {
		_, _ = rm.RemoveDynamicBypassIP(statePath, vpsIP)
	}
}

// ForceVPSEmergencyOff immediately halts VPS supervision and closes sockets independent of Scheduler locks.
func (c *Controller) ForceVPSEmergencyOff() {
	c.tunMu.Lock()
	eng := c.packetEngine
	c.tunMu.Unlock()
	if eng != nil {
		eng.SetVPSSendFunc(nil)
	}

	c.vpsMu.Lock()
	fb := c.vpsFallback
	cancel := c.vpsCancel
	cl := c.vpsClient
	c.vpsFallback = nil
	c.vpsCancel = nil
	c.vpsClient = nil
	c.vpsAddr = ""
	c.vpsHostIP = ""
	c.vpsPSKHex = ""
	c.vpsMu.Unlock()

	if fb != nil {
		fb.ForceDirect("emergency_off")
	}
	if cancel != nil {
		cancel()
	}
	if cl != nil {
		_ = cl.Close()
	}
}

// StartWorkerVPSForwarder launches the Zero-Trust Raw UDP Forwarder on a Worker device
// (binds WAN to TRANSPORT_CELLULAR on Android or IP_UNICAST_IF on Windows; never decrypts payload).
func (c *Controller) StartWorkerVPSForwarder(opts WorkerVPSForwarderOptions) (string, error) {
	if !opts.AllowWhenFlagOff && !config.IsVPSFlagEnabledFromEnv() {
		return "", errors.New("DUO_TRUE_BONDING_VPS_ENABLED is false")
	}
	c.StopWorkerVPSForwarder()

	c.mu.Lock()
	wifiBinder := c.wifiFdBinder
	cellBinder := c.cellularFdBinder
	c.mu.Unlock()

	var allowedIP net.IP
	if strings.TrimSpace(opts.AllowedHostIP) != "" {
		allowedIP = net.ParseIP(strings.TrimSpace(opts.AllowedHostIP))
	}
	fwd, err := vpsrelay.NewWorkerRawUDPForwarder(vpsrelay.ForwarderOptions{
		LANListenAddr:    opts.LANListenAddr,
		VPSAddr:          strings.TrimSpace(opts.VPSAddr),
		AllowedHostIP:    allowedIP,
		LANIfIndex:       opts.LANIfIndex,
		WANIfIndex:       opts.WANIfIndex,
		WifiFdBinder:     wifiBinder,
		CellularFdBinder: cellBinder,
	})
	if err != nil {
		return "", err
	}
	lanAddr, err := fwd.Start()
	if err != nil {
		return "", err
	}

	c.vpsMu.Lock()
	c.vpsWorkerForwarder = fwd
	c.vpsWorkerLANAddr = lanAddr
	c.vpsWorkerTarget = strings.TrimSpace(opts.VPSAddr)
	c.vpsMu.Unlock()
	return lanAddr, nil
}

// StopWorkerVPSForwarder closes the Worker Zero-Trust Raw UDP Forwarder cleanly.
func (c *Controller) StopWorkerVPSForwarder() {
	c.vpsMu.Lock()
	fwd := c.vpsWorkerForwarder
	c.vpsWorkerForwarder = nil
	c.vpsWorkerLANAddr = ""
	c.vpsWorkerTarget = ""
	c.vpsMu.Unlock()
	if fwd != nil {
		_ = fwd.Close()
	}
}

// GetVPSStatus returns the full Phase 2 VPS status snapshot.
func (c *Controller) GetVPSStatus() VPSBondingStatus {
	c.vpsMu.Lock()
	cl := c.vpsClient
	fb := c.vpsFallback
	addr := c.vpsAddr
	hostIP := c.vpsHostIP
	fwd := c.vpsWorkerForwarder
	fwdLan := c.vpsWorkerLANAddr
	fwdTarget := c.vpsWorkerTarget
	c.vpsMu.Unlock()

	st := VPSBondingStatus{
		FlagName:               config.VPSFlagEnvName,
		DefaultEnabled:         config.DefaultTrueBondingVPSEnabled,
		Enabled:                cl != nil || config.IsVPSFlagEnabledFromEnv(),
		Mode:                   vpsrelay.ModeDirect,
		Reason:                 "disabled",
		VPSAddr:                addr,
		VPSHostIP:              hostIP,
		WorkerForwarderRunning: fwd != nil,
		WorkerForwarderLanAddr: fwdLan,
		WorkerForwarderTarget:  fwdTarget,
	}
	if cl != nil {
		st.SessionID = cl.SessionID()
		rs := cl.DownlinkReorderStats()
		st.ReorderHoldMs = rs.HoldWindowMs
		st.ReorderInOrder = rs.InOrderDirect
		st.ReorderReordered = rs.ReorderedOK
		st.ReorderSkipped = rs.SkippedGaps
	}
	if fb != nil {
		snap := fb.Snapshot()
		st.Mode = snap.Mode
		st.Reason = snap.Reason
		st.VPSHealthy = snap.VPSHealthy
		st.AvgRTTMs = snap.AvgRTTMs
		st.LossRate = snap.LossRate
		st.FallbackCount = snap.FallbackCount
		st.RecoveryCount = snap.RecoveryCount
		st.HasHealthyWorkers = snap.HasHealthyWorkers
	}
	if fwd != nil {
		st.WorkerForwarderStats = fwd.Stats()
	}
	return st
}

// GetVPSStatusJSON serializes GetVPSStatus as JSON for C-FFI and gomobile.
func (c *Controller) GetVPSStatusJSON() string {
	b, _ := json.Marshal(c.GetVPSStatus())
	return string(b)
}
