//go:build !windows

package watchdog

import (
	"os"
	"syscall"
)

// IsProcessAlive checks POSIX process existence using signal 0.
func IsProcessAlive(pid int) bool {
	if pid <= 0 {
		return false
	}
	p, err := os.FindProcess(pid)
	if err != nil {
		return false
	}
	return p.Signal(syscall.Signal(0)) == nil
}
