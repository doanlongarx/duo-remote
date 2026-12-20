//go:build !linux

package vpsrelay

import "errors"

// LinuxTUN stub for non-Linux targets (Windows / Android).
type LinuxTUN struct{}

// OpenLinuxTUN returns an error on non-Linux hosts.
func OpenLinuxTUN(_, _ string, _ int) (*LinuxTUN, error) {
	return nil, errors.New("vpsrelay: Linux TUN (/dev/net/tun) is only supported on Linux")
}

func (t *LinuxTUN) Name() string               { return "" }
func (t *LinuxTUN) Read(_ []byte) (int, error) { return 0, errors.New("unsupported") }
func (t *LinuxTUN) Write(_ []byte) (int, error) { return 0, errors.New("unsupported") }
func (t *LinuxTUN) Close() error               { return nil }
