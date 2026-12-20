//go:build !windows

package netif

import (
	"bufio"
	"encoding/hex"
	"net"
	"os"
	"strings"
	"syscall"
	"time"
)

// NewBoundDialer returns a net.Dialer invoking fdBinder (e.g. Android Network.bindSocket)
// on every newly created socket before connect().
func NewBoundDialer(ifIndex int, fdBinder FdBinder, timeout time.Duration) *net.Dialer {
	if timeout <= 0 {
		timeout = 10 * time.Second
	}
	d := &net.Dialer{Timeout: timeout}
	if fdBinder == nil {
		return d
	}
	d.Control = func(network, address string, c syscall.RawConn) error {
		var bindErr error
		ctrlErr := c.Control(func(fd uintptr) {
			bindErr = fdBinder(int(fd))
		})
		if ctrlErr != nil {
			return ctrlErr
		}
		return bindErr
	}
	return d
}

// NewBoundListenConfig returns a net.ListenConfig invoking fdBinder on newly created UDP sockets.
func NewBoundListenConfig(ifIndex int, fdBinder FdBinder) *net.ListenConfig {
	lc := &net.ListenConfig{}
	if fdBinder == nil {
		return lc
	}
	lc.Control = func(network, address string, c syscall.RawConn) error {
		var bindErr error
		ctrlErr := c.Control(func(fd uintptr) {
			bindErr = fdBinder(int(fd))
		})
		if ctrlErr != nil {
			return ctrlErr
		}
		return bindErr
	}
	return lc
}

// readDefaultGateways reads /proc/net/route on Linux/Android (read-only) to map ifIndex -> gateway IP.
func readDefaultGateways() map[int]string {
	out := make(map[int]string)
	f, err := os.Open("/proc/net/route")
	if err != nil {
		return out
	}
	defer f.Close()

	ifaces, _ := net.Interfaces()
	nameToIdx := make(map[string]int, len(ifaces))
	for _, ifc := range ifaces {
		nameToIdx[ifc.Name] = ifc.Index
	}

	sc := bufio.NewScanner(f)
	first := true
	for sc.Scan() {
		if first {
			first = false
			continue
		}
		fields := strings.Fields(sc.Text())
		if len(fields) < 3 {
			continue
		}
		if fields[1] != "00000000" {
			continue
		}
		raw, err := hex.DecodeString(fields[2])
		if err != nil || len(raw) != 4 {
			continue
		}
		// /proc/net/route stores IPv4 in host little-endian order on x86/ARM.
		gw := net.IPv4(raw[3], raw[2], raw[1], raw[0]).String()
		if idx, ok := nameToIdx[fields[0]]; ok {
			if _, exists := out[idx]; !exists {
				out[idx] = gw
			}
		}
	}
	return out
}
