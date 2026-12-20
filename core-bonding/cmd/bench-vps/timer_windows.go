//go:build windows

package main

import "golang.org/x/sys/windows"

var (
	modWinmm            = windows.NewLazySystemDLL("winmm.dll")
	procTimeBeginPeriod = modWinmm.NewProc("timeBeginPeriod")
	procTimeEndPeriod   = modWinmm.NewProc("timeEndPeriod")
)

func enableHighResTimer() func() {
	_, _, _ = procTimeBeginPeriod.Call(1)
	return func() {
		_, _, _ = procTimeEndPeriod.Call(1)
	}
}
