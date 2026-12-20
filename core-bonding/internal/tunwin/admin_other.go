//go:build !windows

package tunwin

// IsRunningAsAdmin is Windows-only; non-Windows returns false for Wintun checks.
func IsRunningAsAdmin() bool {
	return false
}
