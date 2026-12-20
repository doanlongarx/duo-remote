package pairing

import (
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
)

const DefaultBondingPort = 19846

var (
	ErrPeerNotPaired = errors.New("pairing: peer is not trusted")
	ErrQRInvalid     = errors.New("pairing: invalid or expired QR payload")
)

// PairedPeer stores a persisted peer's bonding trust record.
type PairedPeer struct {
	PeerID     string `json:"peerId"`
	DeviceName string `json:"deviceName"`
	OS         string `json:"os"`
	SecretHex  string `json:"secretHex"`
	PairedAtMs int64  `json:"pairedAtMs"`
	Method     string `json:"method"` // "host_consent" | "qr_fallback"
}

// QRFallbackPayload is encoded into the fallback QR URI (`duo-pair://v1?...`) with short expiry.
type QRFallbackPayload struct {
	HostIP      string `json:"hostIp"`
	BondingPort int    `json:"bondingPort"`
	HostID      string `json:"hostId"`
	HostName    string `json:"hostName"`
	TokenID     string `json:"tokenId"`
	SecretHex   string `json:"secretHex"`
	ExpiresAt   int64  `json:"expiresAt"` // unix seconds
	URI         string `json:"uri"`
}

type persistedTrustFile struct {
	Version int          `json:"version"`
	Peers   []PairedPeer `json:"peers"`
}

// TrustStore persists approved pairingSecrets for Host/Worker mutual authentication.
type TrustStore struct {
	mu          sync.RWMutex
	filePath    string
	peers       map[string]PairedPeer
	pendingQRs  map[string]QRFallbackPayload
}

// NewTrustStore loads or initializes a TrustStore (pass empty filePath for in-memory only).
func NewTrustStore(filePath string) (*TrustStore, error) {
	ts := &TrustStore{
		filePath:   filePath,
		peers:      make(map[string]PairedPeer),
		pendingQRs: make(map[string]QRFallbackPayload),
	}
	if filePath != "" {
		if err := ts.load(); err != nil {
			return nil, err
		}
	}
	return ts, nil
}

// GenerateSecretHex creates a cryptographically random 32-byte pairingSecret encoded as hex.
func GenerateSecretHex() (string, error) {
	b, err := duocrypto.RandomBytes(duocrypto.SecretSize)
	if err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

// ApprovePeer generates (or stores provided) 32-byte pairingSecret after 1-tap Host consent.
func (s *TrustStore) ApprovePeer(peerID, deviceName, osName, method, existingSecretHex string) (PairedPeer, error) {
	if peerID == "" {
		return PairedPeer{}, errors.New("empty peerId")
	}
	secHex := existingSecretHex
	if secHex == "" {
		var err error
		secHex, err = GenerateSecretHex()
		if err != nil {
			return PairedPeer{}, err
		}
	} else {
		raw, err := hex.DecodeString(secHex)
		if err != nil || len(raw) < duocrypto.SecretSize {
			return PairedPeer{}, duocrypto.ErrInvalidSecret
		}
	}
	if method == "" {
		method = "host_consent"
	}
	rec := PairedPeer{
		PeerID:     peerID,
		DeviceName: deviceName,
		OS:         osName,
		SecretHex:  secHex,
		PairedAtMs: time.Now().UnixMilli(),
		Method:     method,
	}
	s.mu.Lock()
	s.peers[peerID] = rec
	err := s.saveLocked()
	s.mu.Unlock()
	return rec, err
}

// GetSecret returns the raw 32-byte pairingSecret for a trusted peer.
func (s *TrustStore) GetSecret(peerID string) ([]byte, error) {
	s.mu.RLock()
	rec, ok := s.peers[peerID]
	s.mu.RUnlock()
	if !ok {
		return nil, ErrPeerNotPaired
	}
	raw, err := hex.DecodeString(rec.SecretHex)
	if err != nil || len(raw) < duocrypto.SecretSize {
		return nil, duocrypto.ErrInvalidSecret
	}
	return raw, nil
}

// RevokePeer removes a peer from the trust store.
func (s *TrustStore) RevokePeer(peerID string) error {
	s.mu.Lock()
	delete(s.peers, peerID)
	err := s.saveLocked()
	s.mu.Unlock()
	return err
}

// ListPeers returns all paired peers (secret redacted in JSON views if needed by caller).
func (s *TrustStore) ListPeers() []PairedPeer {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]PairedPeer, 0, len(s.peers))
	for _, p := range s.peers {
		out = append(out, p)
	}
	return out
}

// CreateQRFallback generates a short-lived (default 180s) single-use fallback QR payload.
func (s *TrustStore) CreateQRFallback(hostIP string, bondingPort int, hostID, hostName string, ttl time.Duration) (QRFallbackPayload, error) {
	if bondingPort <= 0 {
		bondingPort = DefaultBondingPort
	}
	if ttl <= 0 {
		ttl = 3 * time.Minute
	}
	secBytes, err := duocrypto.RandomBytes(duocrypto.SecretSize)
	if err != nil {
		return QRFallbackPayload{}, err
	}
	tokBytes := make([]byte, 8)
	if _, err := rand.Read(tokBytes); err != nil {
		return QRFallbackPayload{}, err
	}
	tokenID := hex.EncodeToString(tokBytes)
	exp := time.Now().Add(ttl).Unix()
	q := url.Values{}
	q.Set("host", hostIP)
	q.Set("port", strconv.Itoa(bondingPort))
	q.Set("id", hostID)
	q.Set("name", hostName)
	q.Set("t", tokenID)
	q.Set("s", base64.RawURLEncoding.EncodeToString(secBytes))
	q.Set("exp", strconv.FormatInt(exp, 10))
	uri := "duo-pair://v1?" + q.Encode()

	payload := QRFallbackPayload{
		HostIP:      hostIP,
		BondingPort: bondingPort,
		HostID:      hostID,
		HostName:    hostName,
		TokenID:     tokenID,
		SecretHex:   hex.EncodeToString(secBytes),
		ExpiresAt:   exp,
		URI:         uri,
	}
	s.mu.Lock()
	s.pruneExpiredQRsLocked()
	s.pendingQRs[tokenID] = payload
	s.mu.Unlock()
	return payload, nil
}

// RedeemQR validates a single-use QR token on Host and registers peerID with the QR's pairingSecret.
func (s *TrustStore) RedeemQR(tokenID, peerID, deviceName, osName string) (PairedPeer, error) {
	s.mu.Lock()
	s.pruneExpiredQRsLocked()
	qr, ok := s.pendingQRs[tokenID]
	if ok {
		delete(s.pendingQRs, tokenID)
	}
	s.mu.Unlock()
	if !ok || time.Now().Unix() > qr.ExpiresAt {
		return PairedPeer{}, ErrQRInvalid
	}
	return s.ApprovePeer(peerID, deviceName, osName, "qr_fallback", qr.SecretHex)
}

// ParseQRURI parses a scanned `duo-pair://v1?...` URI on the Worker side.
func ParseQRURI(raw string) (QRFallbackPayload, error) {
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "duo-pair" || u.Host != "v1" {
		return QRFallbackPayload{}, ErrQRInvalid
	}
	q := u.Query()
	hostIP := q.Get("host")
	port, _ := strconv.Atoi(q.Get("port"))
	if port <= 0 {
		port = DefaultBondingPort
	}
	exp, err := strconv.ParseInt(q.Get("exp"), 10, 64)
	if err != nil || hostIP == "" || time.Now().Unix() > exp {
		return QRFallbackPayload{}, ErrQRInvalid
	}
	secBytes, err := base64.RawURLEncoding.DecodeString(q.Get("s"))
	if err != nil || len(secBytes) < duocrypto.SecretSize {
		return QRFallbackPayload{}, ErrQRInvalid
	}
	return QRFallbackPayload{
		HostIP:      hostIP,
		BondingPort: port,
		HostID:      q.Get("id"),
		HostName:    q.Get("name"),
		TokenID:     q.Get("t"),
		SecretHex:   hex.EncodeToString(secBytes),
		ExpiresAt:   exp,
		URI:         raw,
	}, nil
}

func (s *TrustStore) pruneExpiredQRsLocked() {
	now := time.Now().Unix()
	for k, v := range s.pendingQRs {
		if now > v.ExpiresAt {
			delete(s.pendingQRs, k)
		}
	}
}

func (s *TrustStore) load() error {
	data, err := os.ReadFile(s.filePath)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	var f persistedTrustFile
	if err := json.Unmarshal(data, &f); err != nil {
		return fmt.Errorf("parse trust store: %w", err)
	}
	for _, p := range f.Peers {
		if p.PeerID != "" && p.SecretHex != "" {
			s.peers[p.PeerID] = p
		}
	}
	return nil
}

func (s *TrustStore) saveLocked() error {
	if s.filePath == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(s.filePath), 0o700); err != nil {
		return err
	}
	f := persistedTrustFile{
		Version: 1,
		Peers:   make([]PairedPeer, 0, len(s.peers)),
	}
	for _, p := range s.peers {
		f.Peers = append(f.Peers, p)
	}
	data, err := json.MarshalIndent(f, "", "  ")
	if err != nil {
		return err
	}
	tmp := s.filePath + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.filePath)
}
