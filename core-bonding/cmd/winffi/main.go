package main

/*
#include <stdlib.h>
*/
import "C"
import (
	"unsafe"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/engine"
)

//export DuoBonding_GetVersion
func DuoBonding_GetVersion() *C.char {
	return C.CString(config.CoreVersion)
}

//export DuoBonding_IsEnabledDefault
func DuoBonding_IsEnabledDefault() C.int {
	if config.DefaultAdaptiveBondingEnabled {
		return 1
	}
	return 0
}

//export DuoBonding_GetStatusJson
func DuoBonding_GetStatusJson() *C.char {
	return C.CString(engine.StatusJSON())
}

//export DuoBonding_EmergencyOff
func DuoBonding_EmergencyOff() C.int {
	return C.int(engine.EmergencyOff())
}

//export DuoBonding_FreeString
func DuoBonding_FreeString(ptr *C.char) {
	if ptr != nil {
		C.free(unsafe.Pointer(ptr))
	}
}

func main() {}
