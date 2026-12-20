//go:build windows

package watchdog

import "golang.org/x/sys/windows"

const stillActive = 259

// IsProcessAlive checks whether a Windows PID is still running (detects taskkill /F / crashes instantly).
func IsProcessAlive(pid int) bool {
	if pid <= 0 {
		return false
	}
	h, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, uint32(pid))
	if err != nil {
		return false
	}
	defer windows.CloseHandle(h)

	var code uint32
	if err := windows.GetExitCodeProcess(h, &code); err != nil {
		return false
	}
	return code == stillActive
}
