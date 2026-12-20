package tunnel

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"time"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
)

const (
	HandshakeVersion = byte(1)
	HandshakeTimeout = 8 * time.Second
)

var (
	HandshakeMagic = [4]byte{'D', 'U', 'O', 'B'}

	ErrBadMagic       = errors.New("tunnel: invalid handshake magic")
	ErrBadVersion     = errors.New("tunnel: unsupported handshake version")
	ErrPeerRejected   = errors.New("tunnel: host rejected worker authentication")
)

// WorkerMetadata is sent by Worker in ClientHello.
type WorkerMetadata struct {
	DeviceName     string  `json:"deviceName"`
	DeviceModel    string  `json:"deviceModel,omitempty"`
	OS             string  `json:"os"`
	Version        string  `json:"version"`
	WANTransport   string  `json:"wanTransport,omitempty"`   // "cellular" | "wifi" | "ethernet" | "usb_tethering"
	PublicIP       string  `json:"publicIp,omitempty"`       // Worker WAN egress IP (for CGNAT-safe dedup)
	DefaultGateway string  `json:"defaultGateway,omitempty"` // Worker WAN gateway
	SelfTestOK     bool    `json:"selfTestOk"`               // Dual-NIC Wi-Fi + Cellular self-test result
	SelfTestReason string  `json:"selfTestReason,omitempty"` // Model-specific reason if SelfTestOK=false
	ThermalCapPct  float64 `json:"thermalCapPct,omitempty"`  // 1.0 normal, 0.50-0.60 thermal throttled
	DataCapReached bool    `json:"dataCapReached,omitempty"` // Cellular Data Cap reached
	LinkSpeedBps   float64 `json:"linkSpeedBps,omitempty"`   // Measured local Host<->Worker Link_i
	WANSpeedBps    float64 `json:"wanSpeedBps,omitempty"`    // Initial probed WAN_i
	InitialRTTMs   float64 `json:"initialRttMs,omitempty"`   // Initial probed RTT
}

// SecretLookup resolves the 32-byte pairingSecret for a given workerID on the Host.
type SecretLookup func(workerID string) ([]byte, error)

// HandshakeResult contains the authenticated session metadata and HKDF-derived AEAD channel.
type HandshakeResult struct {
	WorkerID string
	Meta     WorkerMetadata
	Channel  *duocrypto.Channel
}

// HandshakeWorker initiates the mutual HKDF-SHA256 handshake from Worker -> Host.
func HandshakeWorker(conn net.Conn, workerID string, meta WorkerMetadata, pairingSecret []byte) (*HandshakeResult, error) {
	if workerID == "" {
		return nil, errors.New("empty workerID")
	}
	if len(pairingSecret) < duocrypto.SecretSize {
		return nil, duocrypto.ErrInvalidSecret
	}
	_ = conn.SetDeadline(time.Now().Add(HandshakeTimeout))
	defer conn.SetDeadline(time.Time{})

	var clientNonce [duocrypto.NonceSize]byte
	rnd, err := duocrypto.RandomBytes(duocrypto.NonceSize)
	if err != nil {
		return nil, err
	}
	copy(clientNonce[:], rnd)

	metaBytes, err := json.Marshal(meta)
	if err != nil {
		return nil, err
	}

	// 1. Send ClientHello: [4B magic | 1B ver | 32B clientNonce | 2B idLen | workerID | 2B metaLen | meta]
	pkt := make([]byte, 0, 4+1+duocrypto.NonceSize+2+len(workerID)+2+len(metaBytes))
	pkt = append(pkt, HandshakeMagic[:]...)
	pkt = append(pkt, HandshakeVersion)
	pkt = append(pkt, clientNonce[:]...)
	pkt = binary.BigEndian.AppendUint16(pkt, uint16(len(workerID)))
	pkt = append(pkt, []byte(workerID)...)
	pkt = binary.BigEndian.AppendUint16(pkt, uint16(len(metaBytes)))
	pkt = append(pkt, metaBytes...)
	if _, err := conn.Write(pkt); err != nil {
		return nil, fmt.Errorf("write client hello: %w", err)
	}

	// 2. Read ServerHello: [4B magic | 1B status | 32B serverNonce | 32B hostProof]
	var srvHdr [5]byte
	if _, err := io.ReadFull(conn, srvHdr[:]); err != nil {
		return nil, fmt.Errorf("read server hello header: %w", err)
	}
	if [4]byte(srvHdr[0:4]) != HandshakeMagic {
		return nil, ErrBadMagic
	}
	if srvHdr[4] != 0x00 {
		return nil, ErrPeerRejected
	}
	var serverNonce [duocrypto.NonceSize]byte
	if _, err := io.ReadFull(conn, serverNonce[:]); err != nil {
		return nil, fmt.Errorf("read server nonce: %w", err)
	}
	var hostProof [32]byte
	if _, err := io.ReadFull(conn, hostProof[:]); err != nil {
		return nil, fmt.Errorf("read host proof: %w", err)
	}

	keys, err := duocrypto.DeriveSessionKeys(pairingSecret, clientNonce, serverNonce, workerID)
	if err != nil {
		return nil, err
	}
	if err := duocrypto.VerifyHandshakeProof(keys.AuthKey, "host", workerID, clientNonce, serverNonce, hostProof[:]); err != nil {
		return nil, err
	}

	// 3. Send ClientFinish: [32B workerProof]
	workerProof := duocrypto.ComputeHandshakeProof(keys.AuthKey, "worker", workerID, clientNonce, serverNonce)
	if _, err := conn.Write(workerProof[:]); err != nil {
		return nil, fmt.Errorf("write worker proof: %w", err)
	}

	ch, err := duocrypto.NewChannel(keys, false)
	if err != nil {
		return nil, err
	}
	return &HandshakeResult{
		WorkerID: workerID,
		Meta:     meta,
		Channel:  ch,
	}, nil
}

// HandshakeHost accepts an inbound Worker connection and runs mutual HKDF-SHA256 authentication.
func HandshakeHost(conn net.Conn, lookup SecretLookup) (*HandshakeResult, error) {
	_ = conn.SetDeadline(time.Now().Add(HandshakeTimeout))
	defer conn.SetDeadline(time.Time{})

	// 1. Read ClientHello
	var hdr [5 + duocrypto.NonceSize + 2]byte
	if _, err := io.ReadFull(conn, hdr[:]); err != nil {
		return nil, fmt.Errorf("read client hello: %w", err)
	}
	if [4]byte(hdr[0:4]) != HandshakeMagic {
		return nil, ErrBadMagic
	}
	if hdr[4] != HandshakeVersion {
		return nil, ErrBadVersion
	}
	var clientNonce [duocrypto.NonceSize]byte
	copy(clientNonce[:], hdr[5:5+duocrypto.NonceSize])
	idLen := int(binary.BigEndian.Uint16(hdr[5+duocrypto.NonceSize:]))
	if idLen <= 0 || idLen > 128 {
		return nil, errors.New("invalid workerID length")
	}
	idBuf := make([]byte, idLen)
	if _, err := io.ReadFull(conn, idBuf); err != nil {
		return nil, err
	}
	workerID := string(idBuf)

	var metaLenBuf [2]byte
	if _, err := io.ReadFull(conn, metaLenBuf[:]); err != nil {
		return nil, err
	}
	metaLen := int(binary.BigEndian.Uint16(metaLenBuf[:]))
	if metaLen > 4096 {
		return nil, errors.New("metadata too large")
	}
	var meta WorkerMetadata
	if metaLen > 0 {
		metaBuf := make([]byte, metaLen)
		if _, err := io.ReadFull(conn, metaBuf); err != nil {
			return nil, err
		}
		_ = json.Unmarshal(metaBuf, &meta)
	}

	secret, err := lookup(workerID)
	if err != nil || len(secret) < duocrypto.SecretSize {
		_, _ = conn.Write(append(HandshakeMagic[:], 0x01))
		return nil, ErrPeerRejected
	}

	var serverNonce [duocrypto.NonceSize]byte
	rnd, err := duocrypto.RandomBytes(duocrypto.NonceSize)
	if err != nil {
		return nil, err
	}
	copy(serverNonce[:], rnd)

	keys, err := duocrypto.DeriveSessionKeys(secret, clientNonce, serverNonce, workerID)
	if err != nil {
		return nil, err
	}
	hostProof := duocrypto.ComputeHandshakeProof(keys.AuthKey, "host", workerID, clientNonce, serverNonce)

	// 2. Send ServerHello
	srvPkt := make([]byte, 0, 5+duocrypto.NonceSize+32)
	srvPkt = append(srvPkt, HandshakeMagic[:]...)
	srvPkt = append(srvPkt, 0x00)
	srvPkt = append(srvPkt, serverNonce[:]...)
	srvPkt = append(srvPkt, hostProof[:]...)
	if _, err := conn.Write(srvPkt); err != nil {
		return nil, fmt.Errorf("write server hello: %w", err)
	}

	// 3. Read & verify ClientFinish
	var workerProof [32]byte
	if _, err := io.ReadFull(conn, workerProof[:]); err != nil {
		return nil, fmt.Errorf("read worker proof: %w", err)
	}
	if err := duocrypto.VerifyHandshakeProof(keys.AuthKey, "worker", workerID, clientNonce, serverNonce, workerProof[:]); err != nil {
		return nil, err
	}

	ch, err := duocrypto.NewChannel(keys, true)
	if err != nil {
		return nil, err
	}
	return &HandshakeResult{
		WorkerID: workerID,
		Meta:     meta,
		Channel:  ch,
	}, nil
}
