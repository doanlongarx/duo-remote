package main

/*
#include <stdlib.h>
*/
import "C"
import (
	"encoding/json"
	"unsafe"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/dedup"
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

//export DuoBonding_ListHostLocalPathsJson
func DuoBonding_ListHostLocalPathsJson() *C.char {
	return C.CString(engine.DefaultController().ListHostLocalPathsJSON())
}

//export DuoBonding_GetSchedulerSnapshotJson
func DuoBonding_GetSchedulerSnapshotJson() *C.char {
	return C.CString(engine.DefaultController().GetSchedulerSnapshotJSON())
}

//export DuoBonding_SetSchedulerConfig
func DuoBonding_SetSchedulerConfig(goodputCapPct C.double, bloatThresholdMs C.double) *C.char {
	engine.DefaultController().SetSchedulerConfig(float64(goodputCapPct), float64(bloatThresholdMs))
	return jsonResult(true, nil, nil)
}

//export DuoBonding_EvaluateWorkerDedupJson
func DuoBonding_EvaluateWorkerDedupJson(hostJsonPtr, workerJsonPtr *C.char) *C.char {
	var host dedup.HostWANInfo
	var worker dedup.WorkerWANInfo
	if err := json.Unmarshal([]byte(C.GoString(hostJsonPtr)), &host); err != nil {
		return jsonResult(false, nil, err)
	}
	if err := json.Unmarshal([]byte(C.GoString(workerJsonPtr)), &worker); err != nil {
		return jsonResult(false, nil, err)
	}
	dec := engine.DefaultController().EvaluateWorkerDedup(host, worker)
	return jsonResult(true, dec, nil)
}

//export DuoBonding_StartWorkerTunnelOptionsJson
func DuoBonding_StartWorkerTunnelOptionsJson(optsJsonPtr *C.char) *C.char {
	var opts engine.WorkerTunnelOptions
	if err := json.Unmarshal([]byte(C.GoString(optsJsonPtr)), &opts); err != nil {
		return jsonResult(false, nil, err)
	}
	err := engine.DefaultController().StartWorkerTunnelWithOptions(opts, false)
	return jsonResult(err == nil, nil, err)
}

//export DuoBonding_UpdateWorkerThermalAndCap
func DuoBonding_UpdateWorkerThermalAndCap(workerIdPtr *C.char, thermalCapPct C.double, dataCapReached C.int) *C.char {
	engine.DefaultController().UpdateWorkerThermalAndCap(C.GoString(workerIdPtr), float64(thermalCapPct), dataCapReached != 0)
	return jsonResult(true, nil, nil)
}

//export DuoBonding_IsWindowsAdmin
func DuoBonding_IsWindowsAdmin() C.int {
	if engine.DefaultController().IsWindowsAdmin() {
		return 1
	}
	return 0
}

//export DuoBonding_StartWindowsHostTunJson
func DuoBonding_StartWindowsHostTunJson(optsJsonPtr *C.char) *C.char {
	var opts engine.WindowsHostTunOptions
	if err := json.Unmarshal([]byte(C.GoString(optsJsonPtr)), &opts); err != nil {
		return jsonResult(false, nil, err)
	}
	infoJson, err := engine.DefaultController().StartWindowsHostTun(opts, false)
	if err != nil {
		return jsonResult(false, nil, err)
	}
	var parsed any
	_ = json.Unmarshal([]byte(infoJson), &parsed)
	return jsonResult(true, parsed, nil)
}

//export DuoBonding_StopHostTun
func DuoBonding_StopHostTun() *C.char {
	engine.DefaultController().StopHostTun()
	return jsonResult(true, nil, nil)
}

//export DuoBonding_GetPacketEngineStatsJson
func DuoBonding_GetPacketEngineStatsJson() *C.char {
	return C.CString(engine.DefaultController().GetPacketEngineStatsJSON())
}

//export DuoBonding_IsVPSEnabledDefault
func DuoBonding_IsVPSEnabledDefault() C.int {
	if config.DefaultTrueBondingVPSEnabled {
		return 1
	}
	return 0
}

//export DuoBonding_StartVPSTrueBondingJson
func DuoBonding_StartVPSTrueBondingJson(optsJsonPtr *C.char) *C.char {
	var opts engine.VPSTrueBondingOptions
	if err := json.Unmarshal([]byte(C.GoString(optsJsonPtr)), &opts); err != nil {
		return jsonResult(false, nil, err)
	}
	st, err := engine.DefaultController().StartVPSTrueBonding(opts)
	return jsonResult(err == nil, st, err)
}

//export DuoBonding_StopVPSTrueBonding
func DuoBonding_StopVPSTrueBonding() *C.char {
	engine.DefaultController().StopVPSTrueBonding()
	return jsonResult(true, engine.DefaultController().GetVPSStatus(), nil)
}

//export DuoBonding_GetVPSStatusJson
func DuoBonding_GetVPSStatusJson() *C.char {
	return C.CString(engine.DefaultController().GetVPSStatusJSON())
}

//export DuoBonding_StartWorkerVPSForwarderJson
func DuoBonding_StartWorkerVPSForwarderJson(optsJsonPtr *C.char) *C.char {
	var opts engine.WorkerVPSForwarderOptions
	if err := json.Unmarshal([]byte(C.GoString(optsJsonPtr)), &opts); err != nil {
		return jsonResult(false, nil, err)
	}
	lanAddr, err := engine.DefaultController().StartWorkerVPSForwarder(opts)
	return jsonResult(err == nil, map[string]string{"lanAddr": lanAddr}, err)
}

//export DuoBonding_StopWorkerVPSForwarder
func DuoBonding_StopWorkerVPSForwarder() *C.char {
	engine.DefaultController().StopWorkerVPSForwarder()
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
