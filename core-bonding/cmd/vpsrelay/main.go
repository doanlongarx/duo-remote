package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"net/netip"
	"os"
	"os/signal"
	"sync"
	"syscall"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/vpsrelay"
)

type statusOutput struct {
	Service               string                  `json:"service"`
	Milestone             string                  `json:"milestone"`
	Version               string                  `json:"version"`
	TrueBondingVPSEnabled bool                    `json:"trueBondingVpsEnabled"`
	AdaptiveBondingFlag   bool                    `json:"adaptiveBondingEnabled"`
	WireVersion           uint8                   `json:"wireVersion"`
	WireHeaderBytes       int                     `json:"wireHeaderBytes"`
	WireTagBytes          int                     `json:"wireTagBytes"`
	WireOverheadBytes     int                     `json:"wireOverheadBytes"`
	DefaultConfig         striping.VPSRelayConfig `json:"defaultConfig"`
}

func main() {
	genKey := flag.Bool("gen-key", false, "generate a random 256-bit (64-hex) PSK and exit")
	showVersion := flag.Bool("version", false, "print duo-vps-relay version and exit")
	checkOnly := flag.Bool("check", false, "print M2.3 status JSON and exit")
	configPath := flag.String("config", "", "path to duo-vps-relay.json configuration file")
	serve := flag.Bool("serve", false, "start encrypted multi-path UDP relay + Linux TUN/NAT (requires DUO_TRUE_BONDING_VPS_ENABLED=true)")
	noTun := flag.Bool("no-tun", false, "run UDP relay without opening /dev/net/tun (for unprivileged local tests)")
	tunName := flag.String("tun-name", "duo-vps0", "Linux TUN device name")
	flag.Parse()

	if *showVersion {
		fmt.Printf("duo-vps-relay %s\n", config.CoreVersion)
		return
	}

	if *genKey {
		psk, err := striping.GeneratePSKHex()
		if err != nil {
			fmt.Fprintf(os.Stderr, "error: %v\n", err)
			os.Exit(1)
		}
		fmt.Println(psk)
		return
	}

	if *checkOnly {
		out := statusOutput{
			Service:               "duo-vps-relay",
			Milestone:             "M2.3-vps-runtime",
			Version:               config.CoreVersion,
			TrueBondingVPSEnabled: config.IsVPSFlagEnabledFromEnv(),
			AdaptiveBondingFlag:   config.IsFlagEnabledFromEnv(),
			WireVersion:           striping.WireVersion,
			WireHeaderBytes:       striping.HeaderSize,
			WireTagBytes:          striping.TagSize,
			WireOverheadBytes:     striping.TotalOverhead,
			DefaultConfig:         striping.DefaultVPSRelayConfig(),
		}
		enc := json.NewEncoder(os.Stdout)
		enc.SetIndent("", "  ")
		_ = enc.Encode(out)
		return
	}

	if *configPath != "" {
		cfg, err := striping.LoadVPSRelayConfig(*configPath)
		if err != nil {
			fmt.Fprintf(os.Stderr, "invalid config: %v\n", err)
			os.Exit(1)
		}
		if !*serve {
			fmt.Printf("duo-vps-relay %s: config valid (listen=%s tun=%s mtu=%d maxClients=%d fec=%v)\n",
				config.CoreVersion, cfg.ListenAddr, cfg.TUNCIDR, cfg.MTU, cfg.MaxClients, cfg.FECEnabled)
			return
		}
		if !config.IsVPSFlagEnabledFromEnv() {
			fmt.Fprintf(os.Stderr, "refusing to serve: %s is disabled (default=false)\n", config.VPSFlagEnvName)
			os.Exit(2)
		}

		var tunDev *vpsrelay.LinuxTUN
		if !*noTun {
			tunDev, err = vpsrelay.OpenLinuxTUN(*tunName, cfg.TUNCIDR, cfg.MTU)
			if err != nil {
				fmt.Fprintf(os.Stderr, "failed to open Linux TUN %s: %v\n", *tunName, err)
				os.Exit(1)
			}
			defer func() {
				_ = tunDev.Close()
			}()
		}

		// Map client inner TUN source IPv4 -> SessionID so downlink return packets route to the right session.
		var ipMapMu sync.RWMutex
		ipToSession := make(map[netip.Addr]uint64)

		var srv *vpsrelay.Server
		srv, err = vpsrelay.NewServer(cfg, vpsrelay.ServerOptions{
			OnPacket: func(sessionID uint64, _ uint16, ipv4Packet []byte) {
				if len(ipv4Packet) >= 20 {
					src := netip.AddrFrom4([4]byte{ipv4Packet[12], ipv4Packet[13], ipv4Packet[14], ipv4Packet[15]})
					ipMapMu.Lock()
					ipToSession[src] = sessionID
					ipMapMu.Unlock()
				}
				if tunDev != nil {
					_, _ = tunDev.Write(ipv4Packet)
				}
			},
		})
		if err != nil {
			fmt.Fprintf(os.Stderr, "failed to create relay server: %v\n", err)
			os.Exit(1)
		}
		addr, err := srv.Start()
		if err != nil {
			fmt.Fprintf(os.Stderr, "failed to start relay server: %v\n", err)
			os.Exit(1)
		}

		// Downlink loop: read return IPv4 packets from Linux TUN and stripe back to the owning Host session.
		if tunDev != nil {
			go func() {
				buf := make([]byte, 2048)
				for {
					n, rErr := tunDev.Read(buf)
					if rErr != nil {
						return
					}
					if n < 20 || (buf[0]>>4) != 4 {
						continue
					}
					dst := netip.AddrFrom4([4]byte{buf[16], buf[17], buf[18], buf[19]})
					ipMapMu.RLock()
					sid, ok := ipToSession[dst]
					ipMapMu.RUnlock()
					if !ok {
						continue
					}
					pkt := make([]byte, n)
					copy(pkt, buf[:n])
					_, _ = srv.SendDownlinkStriped(sid, pkt)
				}
			}()
		}

		if tunDev != nil {
			fmt.Printf("duo-vps-relay %s listening on %s (TUN=%s %s MTU=%d, NAT+Anti-SSRF active)\n",
				config.CoreVersion, addr, tunDev.Name(), cfg.TUNCIDR, cfg.MTU)
		} else {
			fmt.Printf("duo-vps-relay %s listening on %s (--no-tun mode)\n", config.CoreVersion, addr)
		}

		sigCh := make(chan os.Signal, 1)
		signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
		<-sigCh
		fmt.Println("duo-vps-relay shutting down: cleaning up NAT/Anti-SSRF rules and TUN...")
		_ = srv.Close()
		if tunDev != nil {
			_ = tunDev.Close()
		}
		return
	}

	fmt.Printf("duo-vps-relay %s (M2.3, %s=%v)\n",
		config.CoreVersion, config.VPSFlagEnvName, config.IsVPSFlagEnabledFromEnv())
	flag.Usage()
}
