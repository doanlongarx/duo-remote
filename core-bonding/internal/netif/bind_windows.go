//go:build windows

package netif

import (
	"encoding/binary"
	"fmt"
	"net"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	// Windows IPPROTO_IP option IP_UNICAST_IF (MSDN: expects interface index in network byte order).
	winIPUnicastIf = 31
)

// htonl converts a 32-bit host-order uint32 into big-endian network byte order for IP_UNICAST_IF.
func htonl(v uint32) uint32 {
	var b [4]byte
	binary.BigEndian.PutUint32(b[:], v)
	return *(*uint32)(unsafe.Pointer(&b[0]))
}

// BindWindowsSocketToInterface binds a Windows Winsock handle to ifIndex using IP_UNICAST_IF.
func BindWindowsSocketToInterface(fd uintptr, ifIndex int) error {
	if ifIndex <= 0 {
		return nil
	}
	netOrderIdx := int(htonl(uint32(ifIndex)))
	if err := windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IP, winIPUnicastIf, netOrderIdx); err != nil {
		return fmt.Errorf("setsockopt IP_UNICAST_IF(if=%d): %w", ifIndex, err)
	}
	return nil
}

// NewBoundDialer returns a net.Dialer bound via IP_UNICAST_IF to ifIndex (Windows Host/Worker WAN isolation).
func NewBoundDialer(ifIndex int, fdBinder FdBinder, timeout time.Duration) *net.Dialer {
	if timeout <= 0 {
		timeout = 10 * time.Second
	}
	d := &net.Dialer{Timeout: timeout}
	if ifIndex <= 0 && fdBinder == nil {
		return d
	}
	d.Control = func(network, address string, c syscall.RawConn) error {
		var bindErr error
		ctrlErr := c.Control(func(fd uintptr) {
			if fdBinder != nil {
				bindErr = fdBinder(int(fd))
				return
			}
			if ifIndex > 0 {
				bindErr = BindWindowsSocketToInterface(fd, ifIndex)
			}
		})
		if ctrlErr != nil {
			return ctrlErr
		}
		return bindErr
	}
	return d
}

// NewBoundListenConfig returns a net.ListenConfig whose UDP sockets are bound via IP_UNICAST_IF.
func NewBoundListenConfig(ifIndex int, fdBinder FdBinder) *net.ListenConfig {
	lc := &net.ListenConfig{}
	if ifIndex <= 0 && fdBinder == nil {
		return lc
	}
	lc.Control = func(network, address string, c syscall.RawConn) error {
		var bindErr error
		ctrlErr := c.Control(func(fd uintptr) {
			if fdBinder != nil {
				bindErr = fdBinder(int(fd))
				return
			}
			if ifIndex > 0 {
				bindErr = BindWindowsSocketToInterface(fd, ifIndex)
			}
		})
		if ctrlErr != nil {
			return ctrlErr
		}
		return bindErr
	}
	return lc
}

// MIB_IPFORWARDROW layout from Windows iphlpapi.h (56 bytes on 32/64-bit).
type mibIPForwardRow struct {
	ForwardDest      uint32
	ForwardMask      uint32
	ForwardPolicy    uint32
	ForwardNextHop   uint32
	ForwardIfIndex   uint32
	ForwardType      uint32
	ForwardProto     uint32
	ForwardAge       uint32
	ForwardNextHopAS uint32
	ForwardMetric1   uint32
	ForwardMetric2   uint32
	ForwardMetric3   uint32
	ForwardMetric4   uint32
	ForwardMetric5   uint32
}

var (
	modIPHlpAPI          = windows.NewLazySystemDLL("iphlpapi.dll")
	procGetIPForwardTbl  = modIPHlpAPI.NewProc("GetIpForwardTable")
)

// readDefaultGateways queries Windows IPv4 routing table (read-only) to map ifIndex -> default gateway IP.
func readDefaultGateways() map[int]string {
	gateways := make(map[int]string)
	var size uint32
	r1, _, _ := procGetIPForwardTbl.Call(0, uintptr(unsafe.Pointer(&size)), 0)
	if r1 != uintptr(windows.ERROR_INSUFFICIENT_BUFFER) || size < 4 {
		return gateways
	}
	buf := make([]byte, size)
	r1, _, _ = procGetIPForwardTbl.Call(uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&size)), 0)
	if r1 != 0 {
		return gateways
	}
	numEntries := binary.LittleEndian.Uint32(buf[0:4])
	rowSize := unsafe.Sizeof(mibIPForwardRow{})
	for i := uint32(0); i < numEntries; i++ {
		off := 4 + uintptr(i)*rowSize
		if off+rowSize > uintptr(len(buf)) {
			break
		}
		row := (*mibIPForwardRow)(unsafe.Pointer(&buf[off]))
		if row.ForwardDest == 0 && row.ForwardMask == 0 && row.ForwardNextHop != 0 {
			var ipBytes [4]byte
			binary.LittleEndian.PutUint32(ipBytes[:], row.ForwardNextHop)
			gw := net.IPv4(ipBytes[0], ipBytes[1], ipBytes[2], ipBytes[3]).String()
			idx := int(row.ForwardIfIndex)
			if _, exists := gateways[idx]; !exists {
				gateways[idx] = gw
			}
		}
	}
	return gateways
}
