//go:build linux

package vpsrelay

import (
	"fmt"
	"net/netip"
	"os"
	"os/exec"
	"strings"
	"sync"
	"unsafe"

	"golang.org/x/sys/unix"
)

const (
	defaultLinuxTunName = "duo-vps0"
	duoNatChain         = "DUO_VPS_NAT"
	duoFwdChain         = "DUO_VPS_FWD"
)

// LinuxTUN manages the VPS Linux TUN interface (`duo-vps0`), IPv4 forwarding,
// surgical iptables MASQUERADE NAT, and defense-in-depth Anti-SSRF firewall rules.
// Close() cleanly removes all installed iptables rules/chains and closes `/dev/net/tun`.
type LinuxTUN struct {
	mu          sync.Mutex
	file        *os.File
	name        string
	tunCIDR     string
	subnetCIDR  string
	egressIface string
	closed      bool
}

type ifReq struct {
	Name  [unix.IFNAMSIZ]byte
	Flags uint16
	_     [22]byte
}

// OpenLinuxTUN creates and brings up `duo-vps0` with tunCIDR (e.g. "10.251.0.1/24") and mtu (e.g. 1340),
// enables net.ipv4.ip_forward=1, and installs NAT MASQUERADE + Anti-SSRF/metadata DROP rules.
func OpenLinuxTUN(devName, tunCIDR string, mtu int) (*LinuxTUN, error) {
	if devName == "" {
		devName = defaultLinuxTunName
	}
	if mtu <= 0 {
		mtu = 1340
	}
	pfx, err := netip.ParsePrefix(tunCIDR)
	if err != nil || !pfx.Addr().Is4() {
		return nil, fmt.Errorf("vpsrelay: invalid IPv4 tunCIDR %q", tunCIDR)
	}
	subnetCIDR := pfx.Masked().String()

	fd, err := unix.Open("/dev/net/tun", unix.O_RDWR|unix.O_CLOEXEC, 0)
	if err != nil {
		return nil, fmt.Errorf("vpsrelay: open /dev/net/tun: %w", err)
	}

	var req ifReq
	copy(req.Name[:], devName)
	req.Flags = unix.IFF_TUN | unix.IFF_NO_PI
	if _, _, errno := unix.Syscall(unix.SYS_IOCTL, uintptr(fd), uintptr(unix.TUNSETIFF), uintptr(unsafe.Pointer(&req))); errno != 0 {
		_ = unix.Close(fd)
		return nil, fmt.Errorf("vpsrelay: TUNSETIFF(%s): %w", devName, errno)
	}

	actualName := strings.TrimRight(string(req.Name[:]), "\x00")
	file := os.NewFile(uintptr(fd), "/dev/net/tun")
	if file == nil {
		_ = unix.Close(fd)
		return nil, fmt.Errorf("vpsrelay: os.NewFile failed for %s", actualName)
	}

	tun := &LinuxTUN{
		file:       file,
		name:       actualName,
		tunCIDR:    tunCIDR,
		subnetCIDR: subnetCIDR,
	}

	if err := tun.configureNetworking(mtu); err != nil {
		_ = tun.Close()
		return nil, err
	}
	return tun, nil
}

func (t *LinuxTUN) Name() string {
	return t.name
}

func (t *LinuxTUN) Read(p []byte) (int, error) {
	return t.file.Read(p)
}

func (t *LinuxTUN) Write(p []byte) (int, error) {
	return t.file.Write(p)
}

func (t *LinuxTUN) configureNetworking(mtu int) error {
	if err := runCmd("ip", "addr", "replace", t.tunCIDR, "dev", t.name); err != nil {
		return fmt.Errorf("ip addr replace: %w", err)
	}
	if err := runCmd("ip", "link", "set", "dev", t.name, "mtu", fmt.Sprintf("%d", mtu), "up"); err != nil {
		return fmt.Errorf("ip link up: %w", err)
	}
	if err := os.WriteFile("/proc/sys/net/ipv4/ip_forward", []byte("1\n"), 0o644); err != nil {
		_ = runCmd("sysctl", "-w", "net.ipv4.ip_forward=1")
	}

	egress := detectDefaultEgressInterface()
	t.egressIface = egress

	// Clean any stale DUO chains from an unclean previous crash before installing fresh rules.
	t.cleanupFirewall()

	// Defense-in-depth FORWARD chain: hard DROP RFC1918, loopback, cloud metadata 169.254.0.0/16, CGNAT, multicast.
	_ = runCmd("iptables", "-N", duoFwdChain)
	blocked := []string{
		"127.0.0.0/8",
		"169.254.0.0/16",
		"10.0.0.0/8",
		"172.16.0.0/12",
		"192.168.0.0/16",
		"100.64.0.0/10",
		"224.0.0.0/4",
		"240.0.0.0/4",
	}
	for _, cidr := range blocked {
		_ = runCmd("iptables", "-A", duoFwdChain, "-i", t.name, "-d", cidr, "-j", "DROP")
	}
	_ = runCmd("iptables", "-A", duoFwdChain, "-i", t.name, "-j", "ACCEPT")
	_ = runCmd("iptables", "-A", duoFwdChain, "-o", t.name, "-m", "conntrack", "--ctstate", "ESTABLISHED,RELATED", "-j", "ACCEPT")
	_ = runCmd("iptables", "-I", "FORWARD", "1", "-j", duoFwdChain)

	// NAT MASQUERADE chain for VPS single public exit IP.
	_ = runCmd("iptables", "-t", "nat", "-N", duoNatChain)
	if egress != "" {
		_ = runCmd("iptables", "-t", "nat", "-A", duoNatChain, "-s", t.subnetCIDR, "-o", egress, "-j", "MASQUERADE")
	} else {
		_ = runCmd("iptables", "-t", "nat", "-A", duoNatChain, "-s", t.subnetCIDR, "-j", "MASQUERADE")
	}
	_ = runCmd("iptables", "-t", "nat", "-I", "POSTROUTING", "1", "-j", duoNatChain)
	return nil
}

func (t *LinuxTUN) cleanupFirewall() {
	_ = runCmd("iptables", "-D", "FORWARD", "-j", duoFwdChain)
	_ = runCmd("iptables", "-F", duoFwdChain)
	_ = runCmd("iptables", "-X", duoFwdChain)

	_ = runCmd("iptables", "-t", "nat", "-D", "POSTROUTING", "-j", duoNatChain)
	_ = runCmd("iptables", "-t", "nat", "-F", duoNatChain)
	_ = runCmd("iptables", "-t", "nat", "-X", duoNatChain)
}

// Close removes all DUO iptables NAT/Anti-SSRF chains and closes the Linux TUN device cleanly.
func (t *LinuxTUN) Close() error {
	t.mu.Lock()
	if t.closed {
		t.mu.Unlock()
		return nil
	}
	t.closed = true
	f := t.file
	t.mu.Unlock()

	t.cleanupFirewall()
	if f != nil {
		return f.Close()
	}
	return nil
}

func detectDefaultEgressInterface() string {
	out, err := exec.Command("ip", "route", "show", "default").Output()
	if err != nil {
		return ""
	}
	fields := strings.Fields(string(out))
	for i := 0; i < len(fields)-1; i++ {
		if fields[i] == "dev" {
			return fields[i+1]
		}
	}
	return ""
}

func runCmd(name string, args ...string) error {
	cmd := exec.Command(name, args...)
	out, err := cmd.CombinedOutput()
	if err != nil {
		return fmt.Errorf("%s %s: %w (%s)", name, strings.Join(args, " "), err, strings.TrimSpace(string(out)))
	}
	return nil
}
