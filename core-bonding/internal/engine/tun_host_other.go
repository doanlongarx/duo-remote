//go:build !windows

package engine

import (
	"context"
	"errors"
	"io"
	"net"
	"os"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/netif"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/packetengine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
)

// WindowsHostTunOptions stub on non-Windows builds.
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

func (c *Controller) IsWindowsAdmin() bool { return false }

func (c *Controller) StartWindowsHostTun(_ WindowsHostTunOptions, _ bool) (string, error) {
	return "", errors.New("StartWindowsHostTun is Windows-only")
}

// StartAndroidHostTun attaches an Android VpnService TUN file descriptor into gVisor netstack.
// Every Local Path, DNS, and Android < API 33 Local Subnet Bypass socket invokes the registered
// HostSocketProtector (VpnService.protect() + activePhysicalNetwork.bindSocket()) to prevent routing loops.
func (c *Controller) StartAndroidHostTun(tunFd int, mtu int, allowWhenFlagOff bool) error {
	if !allowWhenFlagOff && !config.IsFlagEnabledFromEnv() {
		return errors.New("DUO_ADAPTIVE_BONDING_ENABLED is false")
	}
	if tunFd <= 0 {
		return errors.New("invalid Android VpnService tunFd")
	}
	c.StopHostTun()

	c.mu.Lock()
	hostProtector := c.hostDirectFdBinder
	c.mu.Unlock()

	tunFile := os.NewFile(uintptr(tunFd), "duo-android-tun")
	if tunFile == nil {
		return errors.New("failed to wrap Android tunFd")
	}

	dialProtected := func(ctx context.Context, addr string) (net.Conn, error) {
		d := netif.NewBoundDialer(0, hostProtector, 10*time.Second)
		return d.DialContext(ctx, "tcp4", addr)
	}
	listenProtected := func(ctx context.Context) (net.PacketConn, error) {
		lc := netif.NewBoundListenConfig(0, hostProtector)
		return lc.ListenPacket(ctx, "udp4", ":0")
	}

	eng, err := packetengine.NewEngine(packetengine.EngineConfig{
		MTU:       mtu,
		Scheduler: c.sched,
		DialLocalTCP: func(ctx context.Context, _ string, addr string, _ uint16) (net.Conn, error) {
			return dialProtected(ctx, addr)
		},
		ListenLocalUDP: func(ctx context.Context, _ string) (net.PacketConn, error) {
			return listenProtected(ctx)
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
		// Android < API 33 Local Subnet Bypass (RFC1918/USB forwarded via protected physical socket)
		BypassLocalDialTCP:   dialProtected,
		BypassLocalListenUDP: listenProtected,
	})
	if err != nil {
		_ = tunFile.Close()
		return err
	}

	eng.AttachTUN(tunFile)

	c.tunMu.Lock()
	c.packetEngine = eng
	c.tunCloser = tunFile
	c.tunMu.Unlock()
	return nil
}
