//go:build windows

package tunwin

import (
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sync"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	wintunRingCapacity = 0x400000 // 4 MiB ring buffer for high throughput without drops
)

// WintunAdapter wraps wintun.dll dynamically as a standard io.ReadWriteCloser for gVisor netstack.
type WintunAdapter struct {
	mu      sync.Mutex
	dll     *windows.LazyDLL
	adapter uintptr
	session uintptr
	readEvt windows.Handle
	luid    uint64
	ifIndex int
	name    string
	closed  bool

	procCloseAdapter  *windows.LazyProc
	procEndSession    *windows.LazyProc
	procReceivePacket *windows.LazyProc
	procReleasePacket *windows.LazyProc
	procAllocSend     *windows.LazyProc
	procSendPacket    *windows.LazyProc
}

// ResolveWintunDLL searches standard app/resources paths for wintun.dll.
func ResolveWintunDLL(explicitPath string) string {
	candidates := []string{}
	if explicitPath != "" {
		candidates = append(candidates, explicitPath)
	}
	if exe, err := os.Executable(); err == nil {
		dir := filepath.Dir(exe)
		candidates = append(candidates,
			filepath.Join(dir, "wintun.dll"),
			filepath.Join(dir, "bonding", "wintun.dll"),
			filepath.Join(dir, "..", "resources", "bonding", "wintun.dll"),
		)
	}
	candidates = append(candidates, "wintun.dll")
	for _, c := range candidates {
		if st, err := os.Stat(c); err == nil && !st.IsDir() {
			return c
		}
	}
	return ""
}

// OpenWintun creates a Wintun virtual NIC ("DUO-Bonding") and starts a 4 MiB packet ring session.
// Requires Administrator elevation; refuses cleanly if UAC is absent or wintun.dll is missing.
func OpenWintun(adapterName, dllPath string) (*WintunAdapter, error) {
	if !IsRunningAsAdmin() {
		return nil, ErrAdminRequired
	}
	resolved := ResolveWintunDLL(dllPath)
	if resolved == "" {
		return nil, ErrWintunMissing
	}
	if adapterName == "" {
		adapterName = "DUO-Bonding"
	}

	dll := windows.NewLazyDLL(resolved)
	if err := dll.Load(); err != nil {
		return nil, fmt.Errorf("load wintun.dll (%s): %w", resolved, err)
	}

	procCreate := dll.NewProc("WintunCreateAdapter")
	procClose := dll.NewProc("WintunCloseAdapter")
	procGetLUID := dll.NewProc("WintunGetAdapterLUID")
	procStart := dll.NewProc("WintunStartSession")
	procEnd := dll.NewProc("WintunEndSession")
	procGetWait := dll.NewProc("WintunGetReadWaitEvent")
	procRecv := dll.NewProc("WintunReceivePacket")
	procRel := dll.NewProc("WintunReleaseReceivePacket")
	procAlloc := dll.NewProc("WintunAllocateSendPacket")
	procSend := dll.NewProc("WintunSendPacket")

	nameUTF16, err := windows.UTF16PtrFromString(adapterName)
	if err != nil {
		return nil, err
	}
	typeUTF16, err := windows.UTF16PtrFromString("DUO Adaptive Bonding")
	if err != nil {
		return nil, err
	}

	adapter, _, callErr := procCreate.Call(
		uintptr(unsafe.Pointer(nameUTF16)),
		uintptr(unsafe.Pointer(typeUTF16)),
		0,
	)
	if adapter == 0 {
		return nil, fmt.Errorf("WintunCreateAdapter(%s) failed: %v", adapterName, callErr)
	}

	var luid uint64
	procGetLUID.Call(adapter, uintptr(unsafe.Pointer(&luid)))
	ifIndex, err := luidToIfIndex(luid)
	if err != nil {
		procClose.Call(adapter)
		return nil, err
	}

	session, _, sErr := procStart.Call(adapter, uintptr(wintunRingCapacity))
	if session == 0 {
		procClose.Call(adapter)
		return nil, fmt.Errorf("WintunStartSession failed: %v", sErr)
	}

	readEvt, _, _ := procGetWait.Call(session)
	return &WintunAdapter{
		dll:               dll,
		adapter:           adapter,
		session:           session,
		readEvt:           windows.Handle(readEvt),
		luid:              luid,
		ifIndex:           ifIndex,
		name:              adapterName,
		procCloseAdapter:  procClose,
		procEndSession:    procEnd,
		procReceivePacket: procRecv,
		procReleasePacket: procRel,
		procAllocSend:     procAlloc,
		procSendPacket:    procSend,
	}, nil
}

func (w *WintunAdapter) IfIndex() int  { return w.ifIndex }
func (w *WintunAdapter) LUID() uint64  { return w.luid }
func (w *WintunAdapter) Name() string  { return w.name }

func (w *WintunAdapter) Read(p []byte) (int, error) {
	for {
		w.mu.Lock()
		if w.closed || w.session == 0 {
			w.mu.Unlock()
			return 0, io.EOF
		}
		sess := w.session
		evt := w.readEvt
		w.mu.Unlock()

		var pktSize uint32
		ptr, _, err := w.procReceivePacket.Call(sess, uintptr(unsafe.Pointer(&pktSize)))
		if ptr != 0 {
			n := int(pktSize)
			if n > len(p) {
				n = len(p)
			}
			src := unsafe.Slice((*byte)(unsafe.Pointer(ptr)), n)
			copy(p[:n], src)
			w.procReleasePacket.Call(sess, ptr)
			return n, nil
		}
		if errors.Is(err, windows.ERROR_NO_MORE_ITEMS) {
			_, _ = windows.WaitForSingleObject(evt, 250)
			continue
		}
		return 0, io.EOF
	}
}

func (w *WintunAdapter) Write(p []byte) (int, error) {
	if len(p) == 0 {
		return 0, nil
	}
	w.mu.Lock()
	if w.closed || w.session == 0 {
		w.mu.Unlock()
		return 0, io.EOF
	}
	sess := w.session
	w.mu.Unlock()

	ptr, _, err := w.procAllocSend.Call(sess, uintptr(uint32(len(p))))
	if ptr == 0 {
		return 0, fmt.Errorf("WintunAllocateSendPacket(%d) failed: %v", len(p), err)
	}
	dst := unsafe.Slice((*byte)(unsafe.Pointer(ptr)), len(p))
	copy(dst, p)
	w.procSendPacket.Call(sess, ptr)
	return len(p), nil
}

func (w *WintunAdapter) Close() error {
	w.mu.Lock()
	if w.closed {
		w.mu.Unlock()
		return nil
	}
	w.closed = true
	sess := w.session
	adp := w.adapter
	w.session = 0
	w.adapter = 0
	w.mu.Unlock()

	if sess != 0 {
		w.procEndSession.Call(sess)
	}
	if adp != 0 {
		w.procCloseAdapter.Call(adp)
	}
	return nil
}
