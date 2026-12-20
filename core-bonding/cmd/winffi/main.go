package main

/*
#include <stdlib.h>
*/
import "C"
import (
	"encoding/json"
	"unsafe"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/engine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/pairing"
)

func jsonResult(ok bool, data any, err error) *C.char {
	res := map[string]any{"ok": ok}
	if data != nil {
		res["data"] = data
	}
	if err != nil {
		res["error"] = err.Error()
	}
	b, _ := json.Marshal(res)
	return C.CString(string(b))
}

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

//export DuoBonding_InitTrustStore
func DuoBonding_InitTrustStore(pathPtr *C.char) *C.char {
	err := engine.DefaultController().InitTrustStore(C.GoString(pathPtr))
	return jsonResult(err == nil, nil, err)
}

//export DuoBonding_ApprovePeer
func DuoBonding_ApprovePeer(peerIdPtr, namePtr, osPtr, methodPtr, secretHexPtr *C.char) *C.char {
	rec, err := engine.DefaultController().ApprovePeer(
		C.GoString(peerIdPtr),
		C.GoString(namePtr),
		C.GoString(osPtr),
		C.GoString(methodPtr),
		C.GoString(secretHexPtr),
	)
	return jsonResult(err == nil, rec, err)
}

//export DuoBonding_CreateQRFallback
func DuoBonding_CreateQRFallback(hostIpPtr *C.char, port C.int, hostIdPtr, hostNamePtr *C.char, ttlSec C.int) *C.char {
	qr, err := engine.DefaultController().CreateQRFallback(
		C.GoString(hostIpPtr),
		int(port),
		C.GoString(hostIdPtr),
		C.GoString(hostNamePtr),
		int(ttlSec),
	)
	return jsonResult(err == nil, qr, err)
}

//export DuoBonding_RedeemQR
func DuoBonding_RedeemQR(tokenIdPtr, peerIdPtr, namePtr, osPtr *C.char) *C.char {
	rec, err := engine.DefaultController().RedeemQR(
		C.GoString(tokenIdPtr),
		C.GoString(peerIdPtr),
		C.GoString(namePtr),
		C.GoString(osPtr),
	)
	return jsonResult(err == nil, rec, err)
}

//export DuoBonding_ParseQRURI
func DuoBonding_ParseQRURI(uriPtr *C.char) *C.char {
	qr, err := pairing.ParseQRURI(C.GoString(uriPtr))
	return jsonResult(err == nil, qr, err)
}

//export DuoBonding_RevokePeer
func DuoBonding_RevokePeer(peerIdPtr *C.char) *C.char {
	err := engine.DefaultController().RevokePeer(C.GoString(peerIdPtr))
	return jsonResult(err == nil, nil, err)
}

//export DuoBonding_ListPairedPeersJson
func DuoBonding_ListPairedPeersJson() *C.char {
	return C.CString(engine.DefaultController().ListPairedPeersJSON())
}

//export DuoBonding_StartHostTunnel
func DuoBonding_StartHostTunnel(listenAddrPtr *C.char) *C.char {
	addr, err := engine.DefaultController().StartHostTunnel(C.GoString(listenAddrPtr), false)
	return jsonResult(err == nil, map[string]string{"addr": addr}, err)
}

//export DuoBonding_StopHostTunnel
func DuoBonding_StopHostTunnel() *C.char {
	err := engine.DefaultController().StopHostTunnel()
	return jsonResult(err == nil, nil, err)
}

//export DuoBonding_ConnectedWorkersJson
func DuoBonding_ConnectedWorkersJson() *C.char {
	return C.CString(engine.DefaultController().ConnectedWorkersJSON())
}

//export DuoBonding_StartWorkerTunnel
func DuoBonding_StartWorkerTunnel(hostAddrPtr, workerIdPtr, namePtr, osPtr, secretHexPtr *C.char) *C.char {
	err := engine.DefaultController().StartWorkerTunnel(
		C.GoString(hostAddrPtr),
		C.GoString(workerIdPtr),
		C.GoString(namePtr),
		C.GoString(osPtr),
		C.GoString(secretHexPtr),
		false,
	)
	return jsonResult(err == nil, nil, err)
}

//export DuoBonding_StopWorkerTunnel
func DuoBonding_StopWorkerTunnel() *C.char {
	engine.DefaultController().StopWorkerTunnel()
	return jsonResult(true, nil, nil)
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
