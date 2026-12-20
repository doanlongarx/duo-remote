//go:build windows

package tunwin

import (
	"golang.org/x/sys/windows"
)

// IsRunningAsAdmin returns true if the current process holds an elevated Administrator token.
// Portable builds use this to fail-safe cleanly into Direct Mode when UAC is not granted.
func IsRunningAsAdmin() bool {
	return windows.GetCurrentProcessToken().IsElevated()
}
