package vpsrelay

import (
	"context"
	"errors"
	"fmt"
	"net"
	"sync"
	"sync/atomic"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/netif"
)

// ForwarderOptions configures a Worker Zero-Trust Raw UDP Forwarder.
// Notice: NO PSK, NO SessionKeys, and NO crypto state exist here — the Worker is strictly
// a blind encrypted-datagram relay between Host (LAN/Wi-Fi) and VPS (independent WAN).
type ForwarderOptions struct {
	// LANListenAddr is the Worker's Host-facing UDP address (e.g. "0.0.0.0:0" or "127.0.0.1:0").
	LANListenAddr string
	// VPSAddr is the destination duo-vps-relay UDP address (e.g. "vps.example:19850").
	VPSAddr string
	// AllowedHostIP optionally restricts LAN ingress strictly to the paired Host IP.
	AllowedHostIP net.IP

	// Dual-interface binding (Phase 1 netif reuse):
	//   - Windows: WANIfIndex binds WAN socket via IP_UNICAST_IF.
	//   - Android: CellularFdBinder binds WAN socket via ConnectivityManager Network.bindSocket(TRANSPORT_CELLULAR),
	//              WifiFdBinder binds LAN socket via TRANSPORT_WIFI.
	LANIfIndex       int
	WANIfIndex       int
	WifiFdBinder     netif.FdBinder
	CellularFdBinder netif.FdBinder

	// OnPacketObserved is an optional read-only diagnostic hook (used in tests to verify
	// that the Worker only ever observes ciphertext and never plaintext).
	OnPacketObserved func(direction string, rawDatagram []byte)
}

// ForwarderStats reports blind forwarding telemetry for one Worker Raw UDP Forwarder.
type ForwarderStats struct {
	UplinkPackets     uint64
	DownlinkPackets   uint64
	UplinkBytes       uint64
	DownlinkBytes     uint64
	DroppedForeignLAN uint64
	DroppedForeignWAN uint64
	WANRebinds        uint64
}

// WorkerRawUDPForwarder forwards unmodified encrypted UDP datagrams between Host (LAN)
// and duo-vps-relay (independent WAN: 4G/5G on Android, IP_UNICAST_IF on Windows).
// It NEVER decrypts, inspects, or mutates packet payloads (Zero-Trust).
type WorkerRawUDPForwarder struct {
	opts    ForwarderOptions
	vpsAddr *net.UDPAddr

	mu       sync.RWMutex
	lanConn  *net.UDPConn
	wanConn  *net.UDPConn
	hostAddr *net.UDPAddr
	closed   bool

	uplinkPkts        atomic.Uint64
	downlinkPkts      atomic.Uint64
	uplinkBytes       atomic.Uint64
	downlinkBytes     atomic.Uint64
	droppedForeignLAN atomic.Uint64
	droppedForeignWAN atomic.Uint64
	wanRebinds        atomic.Uint64
}

// NewWorkerRawUDPForwarder validates options and prepares a Zero-Trust Raw UDP Forwarder.
func NewWorkerRawUDPForwarder(opts ForwarderOptions) (*WorkerRawUDPForwarder, error) {
	if opts.VPSAddr == "" {
		return nil, errors.New("vpsrelay: forwarder requires VPSAddr")
	}
	vpsAddr, err := net.ResolveUDPAddr("udp", opts.VPSAddr)
	if err != nil {
		return nil, fmt.Errorf("vpsrelay: resolve VPSAddr %q: %w", opts.VPSAddr, err)
	}
	if opts.LANListenAddr == "" {
		opts.LANListenAddr = "0.0.0.0:0"
	}
	return &WorkerRawUDPForwarder{
		opts:    opts,
		vpsAddr: vpsAddr,
	}, nil
}

// Start opens both the Host-facing LAN UDP socket and the WAN-bound UDP socket,
// returning the Worker's LAN listen address for Host to send encrypted packets to.
func (f *WorkerRawUDPForwarder) Start() (string, error) {
	ctx := context.Background()

	lanLC := netif.NewBoundListenConfig(f.opts.LANIfIndex, f.opts.WifiFdBinder)
	lanPC, err := lanLC.ListenPacket(ctx, "udp", f.opts.LANListenAddr)
	if err != nil {
		return "", fmt.Errorf("vpsrelay: worker lan listen: %w", err)
	}
	lanConn, ok := lanPC.(*net.UDPConn)
	if !ok {
		_ = lanPC.Close()
		return "", errors.New("vpsrelay: lan packet conn is not *net.UDPConn")
	}
	_ = lanConn.SetReadBuffer(4 * 1024 * 1024)
	_ = lanConn.SetWriteBuffer(4 * 1024 * 1024)

	wanConn, err := f.openWANConn(ctx)
	if err != nil {
		_ = lanConn.Close()
		return "", err
	}

	f.mu.Lock()
	if f.closed {
		f.mu.Unlock()
		_ = lanConn.Close()
		_ = wanConn.Close()
		return "", errors.New("vpsrelay: forwarder already closed")
	}
	f.lanConn = lanConn
	f.wanConn = wanConn
	f.mu.Unlock()

	go f.lanToWANLoop(lanConn)
	go f.wanToLANLoop(wanConn)

	return lanConn.LocalAddr().String(), nil
}

func (f *WorkerRawUDPForwarder) openWANConn(ctx context.Context) (*net.UDPConn, error) {
	network := "udp4"
	bindAddr := "0.0.0.0:0"
	if f.vpsAddr.IP != nil && f.vpsAddr.IP.IsLoopback() {
		bindAddr = "127.0.0.1:0"
	}
	wanLC := netif.NewBoundListenConfig(f.opts.WANIfIndex, f.opts.CellularFdBinder)
	wanPC, err := wanLC.ListenPacket(ctx, network, bindAddr)
	if err != nil {
		return nil, fmt.Errorf("vpsrelay: worker wan bind: %w", err)
	}
	wanConn, ok := wanPC.(*net.UDPConn)
	if !ok {
		_ = wanPC.Close()
		return nil, errors.New("vpsrelay: wan packet conn is not *net.UDPConn")
	}
	_ = wanConn.SetReadBuffer(4 * 1024 * 1024)
	_ = wanConn.SetWriteBuffer(4 * 1024 * 1024)
	return wanConn, nil
}

// RebindWAN opens a fresh WAN-bound UDP socket and closes the previous one
// (simulates or recovers from 4G/5G cell tower / CGNAT IP+port roaming).
func (f *WorkerRawUDPForwarder) RebindWAN() (string, error) {
	newWAN, err := f.openWANConn(context.Background())
	if err != nil {
		return "", err
	}
	f.mu.Lock()
	if f.closed {
		f.mu.Unlock()
		_ = newWAN.Close()
		return "", errors.New("vpsrelay: forwarder closed")
	}
	oldWAN := f.wanConn
	f.wanConn = newWAN
	f.mu.Unlock()

	if oldWAN != nil {
		_ = oldWAN.Close()
	}
	f.wanRebinds.Add(1)
	go f.wanToLANLoop(newWAN)
	return newWAN.LocalAddr().String(), nil
}

// LANAddr returns the Worker's Host-facing UDP address.
func (f *WorkerRawUDPForwarder) LANAddr() string {
	f.mu.RLock()
	defer f.mu.RUnlock()
	if f.lanConn == nil {
		return ""
	}
	return f.lanConn.LocalAddr().String()
}

// WANAddr returns the Worker's current outbound WAN UDP address.
func (f *WorkerRawUDPForwarder) WANAddr() string {
	f.mu.RLock()
	defer f.mu.RUnlock()
	if f.wanConn == nil {
		return ""
	}
	return f.wanConn.LocalAddr().String()
}

// Stats returns forwarding telemetry counters.
func (f *WorkerRawUDPForwarder) Stats() ForwarderStats {
	return ForwarderStats{
		UplinkPackets:     f.uplinkPkts.Load(),
		DownlinkPackets:   f.downlinkPkts.Load(),
		UplinkBytes:       f.uplinkBytes.Load(),
		DownlinkBytes:     f.downlinkBytes.Load(),
		DroppedForeignLAN: f.droppedForeignLAN.Load(),
		DroppedForeignWAN: f.droppedForeignWAN.Load(),
		WANRebinds:        f.wanRebinds.Load(),
	}
}

// Close shuts down both LAN and WAN sockets cleanly.
func (f *WorkerRawUDPForwarder) Close() error {
	f.mu.Lock()
	f.closed = true
	lan := f.lanConn
	wan := f.wanConn
	f.lanConn = nil
	f.wanConn = nil
	f.mu.Unlock()
	var err1, err2 error
	if lan != nil {
		err1 = lan.Close()
	}
	if wan != nil {
		err2 = wan.Close()
	}
	if err1 != nil {
		return err1
	}
	return err2
}

func (f *WorkerRawUDPForwarder) lanToWANLoop(lan *net.UDPConn) {
	buf := make([]byte, 2048)
	for {
		n, src, err := lan.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if f.opts.AllowedHostIP != nil && !src.IP.Equal(f.opts.AllowedHostIP) {
			f.droppedForeignLAN.Add(1)
			continue
		}

		// Record latest Host LAN address for return downlink datagrams.
		srcCopy := &net.UDPAddr{
			IP:   append(net.IP(nil), src.IP...),
			Port: src.Port,
			Zone: src.Zone,
		}
		f.mu.Lock()
		f.hostAddr = srcCopy
		wan := f.wanConn
		f.mu.Unlock()
		if wan == nil {
			continue
		}

		if f.opts.OnPacketObserved != nil {
			rawCopy := make([]byte, n)
			copy(rawCopy, buf[:n])
			f.opts.OnPacketObserved("uplink", rawCopy)
		}

		// Blindly forward the exact encrypted bytes unmodified to VPS.
		if _, err := wan.WriteToUDP(buf[:n], f.vpsAddr); err == nil {
			f.uplinkPkts.Add(1)
			f.uplinkBytes.Add(uint64(n))
		}
	}
}

func (f *WorkerRawUDPForwarder) wanToLANLoop(wan *net.UDPConn) {
	buf := make([]byte, 2048)
	for {
		n, src, err := wan.ReadFromUDP(buf)
		if err != nil {
			return
		}
		// Strictly accept WAN datagrams ONLY from the configured VPS endpoint (anti-reflection).
		if !src.IP.Equal(f.vpsAddr.IP) || src.Port != f.vpsAddr.Port {
			f.droppedForeignWAN.Add(1)
			continue
		}

		f.mu.RLock()
		lan := f.lanConn
		hostAddr := f.hostAddr
		f.mu.RUnlock()
		if lan == nil || hostAddr == nil {
			continue
		}

		if f.opts.OnPacketObserved != nil {
			rawCopy := make([]byte, n)
			copy(rawCopy, buf[:n])
			f.opts.OnPacketObserved("downlink", rawCopy)
		}

		// Blindly forward the exact encrypted bytes unmodified back to Host.
		if _, err := lan.WriteToUDP(buf[:n], hostAddr); err == nil {
			f.downlinkPkts.Add(1)
			f.downlinkBytes.Add(uint64(n))
		}
	}
}
