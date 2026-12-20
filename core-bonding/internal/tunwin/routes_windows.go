//go:build windows

package tunwin

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	afInet = 2
)

// Exact Windows IP Helper API MIB_IPFORWARD_ROW2 structure (104 bytes on x64).
// Matches netioapi.h so CreateIpForwardEntry2 / DeleteIpForwardEntry2 / GetIpForwardTable2
// operate natively without spawning netsh/route subprocesses.
type sockAddrInet struct {
	Family uint16
	Port   uint16
	Addr   [4]byte
	Zero   [20]byte // Pad to 28 bytes (sizeof(SOCKADDR_INET))
}

type ipAddressPrefix struct {
	Prefix       sockAddrInet
	PrefixLength uint8
	_            [3]byte
}

type mibIPForwardRow2 struct {
	InterfaceLuid        uint64
	InterfaceIndex       uint32
	DestinationPrefix    ipAddressPrefix
	NextHop              sockAddrInet
	SitePrefixLength     uint8
	_                    [3]byte
	ValidLifetime        uint32
	PreferredLifetime    uint32
	Metric               uint32
	Protocol             uint32
	Loopback             uint8
	AutoconfigureAddress uint8
	Publish              uint8
	Immortal             uint8
	Age                  uint32
	Origin               uint32
}

type mibIPForwardTable2 struct {
	NumEntries uint32
	_          uint32
	Table      [1]mibIPForwardRow2
}

var (
	modIPHlpAPI                 = windows.NewLazySystemDLL("iphlpapi.dll")
	procInitializeIPForward     = modIPHlpAPI.NewProc("InitializeIpForwardEntry")
	procCreateIPForwardEntry2   = modIPHlpAPI.NewProc("CreateIpForwardEntry2")
	procDeleteIPForwardEntry2   = modIPHlpAPI.NewProc("DeleteIpForwardEntry2")
	procGetIPForwardTable2      = modIPHlpAPI.NewProc("GetIpForwardTable2")
	procFreeMibTable            = modIPHlpAPI.NewProc("FreeMibTable")
	procConvertIdxToLuid        = modIPHlpAPI.NewProc("ConvertInterfaceIndexToLuid")
	procConvertLuidToIdx        = modIPHlpAPI.NewProc("ConvertInterfaceLuidToIndex")
)

// WindowsRouteBackend executes IPv4 route operations directly through Windows iphlpapi.dll.
type WindowsRouteBackend struct {
	OnCloseAdapter func(name string) error
}

func (b *WindowsRouteBackend) buildRow(r RouteEntry) (mibIPForwardRow2, error) {
	var row mibIPForwardRow2
	procInitializeIPForward.Call(uintptr(unsafe.Pointer(&row)))

	pfx, err := netip.ParsePrefix(r.Prefix)
	if err != nil || !pfx.Addr().Is4() {
		return row, fmt.Errorf("invalid IPv4 CIDR %q", r.Prefix)
	}
	var luid uint64
	if r1, _, _ := procConvertIdxToLuid.Call(uintptr(uint32(r.IfIndex)), uintptr(unsafe.Pointer(&luid))); r1 != 0 {
		return row, fmt.Errorf("ConvertInterfaceIndexToLuid(%d) failed: %d", r.IfIndex, r1)
	}

	row.InterfaceLuid = luid
	row.InterfaceIndex = uint32(r.IfIndex)
	row.DestinationPrefix.Prefix.Family = afInet
	row.DestinationPrefix.Prefix.Addr = pfx.Addr().As4()
	row.DestinationPrefix.PrefixLength = uint8(pfx.Bits())

	row.NextHop.Family = afInet
	if r.NextHop != "" {
		if nh, err := netip.ParseAddr(r.NextHop); err == nil && nh.Is4() {
			row.NextHop.Addr = nh.As4()
		}
	}
	row.Metric = r.Metric
	return row, nil
}

func (b *WindowsRouteBackend) AddRoute(r RouteEntry) error {
	if !IsRunningAsAdmin() {
		return ErrAdminRequired
	}
	row, err := b.buildRow(r)
	if err != nil {
		return err
	}
	r1, _, _ := procCreateIPForwardEntry2.Call(uintptr(unsafe.Pointer(&row)))
	// ERROR_OBJECT_ALREADY_EXISTS (5010) is treated as idempotent success.
	if r1 != 0 && r1 != 5010 {
		return fmt.Errorf("CreateIpForwardEntry2(%s) failed: code %d", r.Prefix, r1)
	}
	return nil
}

func (b *WindowsRouteBackend) DeleteRoute(r RouteEntry) error {
	if !IsRunningAsAdmin() {
		return ErrAdminRequired
	}
	row, err := b.buildRow(r)
	if err != nil {
		return err
	}
	r1, _, _ := procDeleteIPForwardEntry2.Call(uintptr(unsafe.Pointer(&row)))
	// ERROR_NOT_FOUND (1168) is idempotent success during Fail-Open cleanup.
	if r1 != 0 && r1 != 1168 {
		return fmt.Errorf("DeleteIpForwardEntry2(%s) failed: code %d", r.Prefix, r1)
	}
	return nil
}

func (b *WindowsRouteBackend) ListRoutes() ([]RouteEntry, error) {
	var tblPtr *mibIPForwardTable2
	r1, _, _ := procGetIPForwardTable2.Call(uintptr(afInet), uintptr(unsafe.Pointer(&tblPtr)))
	if r1 != 0 || tblPtr == nil {
		return nil, fmt.Errorf("GetIpForwardTable2 failed: code %d", r1)
	}
	defer procFreeMibTable.Call(uintptr(unsafe.Pointer(tblPtr)))

	count := int(tblPtr.NumEntries)
	rows := unsafe.Slice(&tblPtr.Table[0], count)
	out := make([]RouteEntry, 0, count)
	for _, row := range rows {
		if row.DestinationPrefix.Prefix.Family != afInet {
			continue
		}
		dst := net.IPv4(
			row.DestinationPrefix.Prefix.Addr[0],
			row.DestinationPrefix.Prefix.Addr[1],
			row.DestinationPrefix.Prefix.Addr[2],
			row.DestinationPrefix.Prefix.Addr[3],
		)
		nh := net.IPv4(
			row.NextHop.Addr[0],
			row.NextHop.Addr[1],
			row.NextHop.Addr[2],
			row.NextHop.Addr[3],
		)
		out = append(out, RouteEntry{
			Prefix:  fmt.Sprintf("%s/%d", dst.String(), row.DestinationPrefix.PrefixLength),
			NextHop: nh.String(),
			IfIndex: int(row.InterfaceIndex),
			Metric:  row.Metric,
		})
	}
	return out, nil
}

func (b *WindowsRouteBackend) CloseAdapter(name string) error {
	if b.OnCloseAdapter != nil {
		return b.OnCloseAdapter(name)
	}
	return nil
}

func luidToIfIndex(luid uint64) (int, error) {
	var idx uint32
	r1, _, _ := procConvertLuidToIdx.Call(uintptr(unsafe.Pointer(&luid)), uintptr(unsafe.Pointer(&idx)))
	if r1 != 0 {
		return 0, errors.New("ConvertInterfaceLuidToIndex failed")
	}
	return int(idx), nil
}

var _ = binary.BigEndian
