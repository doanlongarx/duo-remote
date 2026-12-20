//go:build windows

package engine

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/netif"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/packetengine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunwin"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/watchdog"
)

// WindowsHostTunOptions configures Wintun + /1 split routes + Watchdog heartbeat on Windows Host.
type WindowsHostTunOptions struct {
	AdapterName      string   `json:"adapterName"`
	WintunDllPath    string   `json:"wintunDllPath"`
	MTU              int      `json:"mtu"`
	StateDir         string   `json:"stateDir"`
	WorkerIPs        []string `json:"workerIps"`
	ControlEndpoints []string `json:"controlEndpoints"`
	VPSIPs           []string `json:"vpsIps"`
	UpstreamDNS      string   `json:"upstreamDns"`
}

// IsWindowsAdmin reports whether the current Windows process holds Administrator (UAC) elevation.
func (c *Controller) IsWindowsAdmin() bool {
	return tunwin.IsRunningAsAdmin()
}

// StartWindowsHostTun initializes Wintun, backs up original routing, installs 0.0.0.0/1 + 128.0.0.0/1
// + LAN/USB/Worker/Control bypass routes, binds Host sockets via IP_UNICAST_IF, starts gVisor netstack,
// and starts 1s heartbeat emissions for independent duo-watchdog.exe.
func (c *Controller) StartWindowsHostTun(opts WindowsHostTunOptions, allowWhenFlagOff bool) (string, error) {
	if !allowWhenFlagOff && !config.IsFlagEnabledFromEnv() {
		return "", errors.New("DUO_ADAPTIVE_BONDING_ENABLED is false")
	}
	if !tunwin.IsRunningAsAdmin() {
		return "", tunwin.ErrAdminRequired
	}

	localPaths, err := c.RefreshHostInterfaces()
	if err != nil || len(localPaths) == 0 {
		return "", errors.New("không tìm thấy card mạng vật lý đang hoạt động trên Host")
	}
	primary := localPaths[0]
	for _, p := range localPaths {
		if p.Gateway != "" {
			primary = p
			break
		}
	}

	adp, err := tunwin.OpenWintun(opts.AdapterName, opts.WintunDllPath)
	if err != nil {
		return "", err
	}

	stateDir := opts.StateDir
	if stateDir == "" {
		pd := os.Getenv("ProgramData")
		if pd == "" {
			pd = os.TempDir()
		}
		stateDir = filepath.Join(pd, "DUO-Bonding")
	}
	statePath := filepath.Join(stateDir, "route-backup.json")
	hbPath := filepath.Join(stateDir, "heartbeat.json")

	rm := tunwin.NewRouteManager(&tunwin.WindowsRouteBackend{
		OnCloseAdapter: func(_ string) error { return adp.Close() },
	})
	_, err = rm.ApplySplitRoutes(tunwin.ApplyConfig{
		StateFilePath:          statePath,
		EnginePID:              os.Getpid(),
		TunAdapterName:         adp.Name(),
		TunIfIndex:             adp.IfIndex(),
		TunIPv4:                "10.250.0.1",
		OriginalDefaultIfIndex: primary.Index,
		OriginalDefaultGateway: primary.Gateway,
		OriginalLocalIP:        primary.IPv4,
		OriginalSubnet:         primary.Subnet,
		WorkerIPs:              opts.WorkerIPs,
		ControlEndpoints:       opts.ControlEndpoints,
		VPSIPs:                 opts.VPSIPs,
	})
	if err != nil {
		_ = adp.Close()
		return "", err
	}

	// Build interface lookup map so Local Path sockets ALWAYS bind via IP_UNICAST_IF (Anti-Routing Loop).
	lookupIfIndex := func(pathID string) int {
		for _, p := range c.ifMgr.Snapshot() {
			if p.PathID() == pathID {
				return p.Index
			}
		}
		return primary.Index
	}

	eng, err := packetengine.NewEngine(packetengine.EngineConfig{
		MTU:         opts.MTU,
		UpstreamDNS: opts.UpstreamDNS,
		Scheduler:   c.sched,
		DialLocalTCP: func(ctx context.Context, pathID, addr string, _ uint16) (net.Conn, error) {
			d := netif.NewBoundDialer(lookupIfIndex(pathID), nil, 10*time.Second)
			return d.DialContext(ctx, "tcp4", addr)
		},
		ListenLocalUDP: func(ctx context.Context, pathID string) (net.PacketConn, error) {
			lc := netif.NewBoundListenConfig(lookupIfIndex(pathID), nil)
			return lc.ListenPacket(ctx, "udp4", ":0")
		},
		DialWorkerTCP: func(_ context.Context, workerID, host string, port uint16) (io.ReadWriteCloser, error) {
			c.mu.Lock()
			hs := c.hostServer
			c.mu.Unlock()
			if hs == nil {
				return nil, errors.New("host tunnel server not running")
			}
			ws, ok := hs.GetWorker(workerID)
			if !ok {
				return nil, errors.New("worker not connected")
			}
			return ws.DialTCP(host, port)
		},
		AssociateWorkerUDP: func(_ context.Context, workerID string) (*socks.UDPRelayConn, error) {
			c.mu.Lock()
			hs := c.hostServer
			c.mu.Unlock()
			if hs == nil {
				return nil, errors.New("host tunnel server not running")
			}
			ws, ok := hs.GetWorker(workerID)
			if !ok {
				return nil, errors.New("worker not connected")
			}
			return ws.AssociateUDP()
		},
	})
	if err != nil {
		_, _ = rm.RestoreOriginalRoutes(statePath)
		_ = adp.Close()
		return "", err
	}

	eng.AttachTUN(adp)

	hbCtx, hbCancel := context.WithCancel(context.Background())
	_ = watchdog.WriteHeartbeat(hbPath, watchdog.HeartbeatPayload{
		EnginePID:      os.Getpid(),
		UpdatedAtMs:    time.Now().UnixMilli(),
		Active:         true,
		RouteStatePath: statePath,
	})
	go func() {
		ticker := time.NewTicker(1 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-hbCtx.Done():
				return
			case <-ticker.C:
				_ = watchdog.WriteHeartbeat(hbPath, watchdog.HeartbeatPayload{
					EnginePID:      os.Getpid(),
					UpdatedAtMs:    time.Now().UnixMilli(),
					Active:         true,
					RouteStatePath: statePath,
				})
			}
		}
	}()

	c.tunMu.Lock()
	c.packetEngine = eng
	c.tunCloser = adp
	c.tunCancel = hbCancel
	c.winRouteMgr = rm
	c.winRouteStatePath = statePath
	c.winHeartbeatPath = hbPath
	c.tunMu.Unlock()

	b, _ := json.Marshal(map[string]any{
		"adapterName": adp.Name(),
		"tunIfIndex":  adp.IfIndex(),
		"primaryIf":   primary.Name,
		"statePath":   statePath,
		"hbPath":      hbPath,
	})
	return string(b), nil
}

// StartAndroidHostTun is unavailable on Windows builds.
func (c *Controller) StartAndroidHostTun(_ int, _ int, _ bool) error {
	return errors.New("StartAndroidHostTun is Android-only")
}
