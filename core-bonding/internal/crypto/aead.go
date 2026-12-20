package crypto

import (
	"crypto/cipher"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math"
	"sync"
	"sync/atomic"

	"golang.org/x/crypto/chacha20poly1305"
)

const (
	// WireFrameHeaderSize = 1B frameType + 8B seqNum + 4B payloadLen = 13 bytes.
	WireFrameHeaderSize = 13
	// MaxFramePayloadSize caps individual AEAD frames at 256 KiB to bound allocations.
	MaxFramePayloadSize = 256 * 1024
)

var (
	DirectionW2H = [4]byte{'W', '2', 'H', 0}
	DirectionH2W = [4]byte{'H', '2', 'W', 0}

	ErrSeqExhausted  = errors.New("aead: sequence counter exhausted, rekey required")
	ErrFrameTooLarge = errors.New("aead: frame payload exceeds maximum size")
	ErrAuthFailed    = errors.New("aead: authentication tag verification failed")
)

// Channel provides authenticated, replay-protected ChaCha20-Poly1305 framing for one session.
type Channel struct {
	txAEAD   cipher.AEAD
	rxAEAD   cipher.AEAD
	txDir    [4]byte
	rxDir    [4]byte
	txSeq    atomic.Uint64
	rxWindow *ReplayWindow
	devPlain bool
}

// NewChannel builds a bidirectional AEAD channel using derived HKDF keys.
// isHost=true sets tx=H2W, rx=W2H; isHost=false sets tx=W2H, rx=H2W.
func NewChannel(keys *SessionKeys, isHost bool) (*Channel, error) {
	if keys == nil {
		return nil, errors.New("nil session keys")
	}
	var txKey, rxKey []byte
	var txDir, rxDir [4]byte
	if isHost {
		txKey = keys.H2WKey[:]
		rxKey = keys.W2HKey[:]
		txDir = DirectionH2W
		rxDir = DirectionW2H
	} else {
		txKey = keys.W2HKey[:]
		rxKey = keys.H2WKey[:]
		txDir = DirectionW2H
		rxDir = DirectionH2W
	}
	txAEAD, err := chacha20poly1305.New(txKey)
	if err != nil {
		return nil, err
	}
	rxAEAD, err := chacha20poly1305.New(rxKey)
	if err != nil {
		return nil, err
	}
	return &Channel{
		txAEAD:   txAEAD,
		rxAEAD:   rxAEAD,
		txDir:    txDir,
		rxDir:    rxDir,
		rxWindow: NewReplayWindow(),
		devPlain: IsCryptoDisabledInBuild(),
	}, nil
}

func makeNonce(dir [4]byte, seq uint64) [chacha20poly1305.NonceSize]byte {
	var nonce [chacha20poly1305.NonceSize]byte
	copy(nonce[0:4], dir[:])
	binary.BigEndian.PutUint64(nonce[4:12], seq)
	return nonce
}

func makeAAD(dir [4]byte, seq uint64, frameType byte) [13]byte {
	var aad [13]byte
	copy(aad[0:4], dir[:])
	binary.BigEndian.PutUint64(aad[4:12], seq)
	aad[12] = frameType
	return aad
}

// SealFrame encrypts plaintext into a self-contained wire frame:
// [1B frameType | 8B seqNum | 4B cipherLen | ciphertext+16B tag].
func (c *Channel) SealFrame(frameType byte, plaintext []byte) ([]byte, uint64, error) {
	if len(plaintext) > MaxFramePayloadSize {
		return nil, 0, ErrFrameTooLarge
	}
	seq := c.txSeq.Add(1)
	if seq >= math.MaxUint64-1 {
		return nil, 0, ErrSeqExhausted
	}
	var body []byte
	if c.devPlain {
		body = plaintext
	} else {
		nonce := makeNonce(c.txDir, seq)
		aad := makeAAD(c.txDir, seq, frameType)
		body = c.txAEAD.Seal(nil, nonce[:], plaintext, aad[:])
	}
	out := make([]byte, WireFrameHeaderSize+len(body))
	out[0] = frameType
	binary.BigEndian.PutUint64(out[1:9], seq)
	binary.BigEndian.PutUint32(out[9:13], uint32(len(body)))
	copy(out[WireFrameHeaderSize:], body)
	return out, seq, nil
}

// OpenFrame authenticates, replay-checks, and decrypts a full wire frame.
func (c *Channel) OpenFrame(raw []byte) (frameType byte, seq uint64, plaintext []byte, err error) {
	if len(raw) < WireFrameHeaderSize {
		return 0, 0, nil, io.ErrUnexpectedEOF
	}
	frameType = raw[0]
	seq = binary.BigEndian.Uint64(raw[1:9])
	bodyLen := binary.BigEndian.Uint32(raw[9:13])
	if int(bodyLen) != len(raw)-WireFrameHeaderSize || int(bodyLen) > MaxFramePayloadSize+chacha20poly1305.Overhead {
		return 0, 0, nil, ErrFrameTooLarge
	}
	return c.openParts(frameType, seq, raw[WireFrameHeaderSize:])
}

func (c *Channel) openParts(frameType byte, seq uint64, body []byte) (byte, uint64, []byte, error) {
	// Step 1: Reject zero/duplicate/too-old sequence numbers before touching AEAD state.
	if err := c.rxWindow.Check(seq); err != nil {
		return 0, seq, nil, err
	}
	var plain []byte
	if c.devPlain {
		plain = make([]byte, len(body))
		copy(plain, body)
	} else {
		nonce := makeNonce(c.rxDir, seq)
		aad := makeAAD(c.rxDir, seq, frameType)
		var err error
		plain, err = c.rxAEAD.Open(nil, nonce[:], body, aad[:])
		if err != nil {
			return 0, seq, nil, fmt.Errorf("%w: %v", ErrAuthFailed, err)
		}
	}
	// Step 2: Commit sequence number ONLY after AEAD tag verification succeeds.
	if err := c.rxWindow.Commit(seq); err != nil {
		return 0, seq, nil, err
	}
	return frameType, seq, plain, nil
}

// FramedTransport wraps an io.ReadWriteCloser with thread-safe AEAD frame I/O.
type FramedTransport struct {
	rwc   io.ReadWriteCloser
	ch    *Channel
	txMu  sync.Mutex
	rxMu  sync.Mutex
}

// NewFramedTransport creates a thread-safe AEAD frame reader/writer.
func NewFramedTransport(rwc io.ReadWriteCloser, ch *Channel) *FramedTransport {
	return &FramedTransport{rwc: rwc, ch: ch}
}

// WriteFrame seals and writes a single authenticated frame.
func (t *FramedTransport) WriteFrame(frameType byte, payload []byte) error {
	t.txMu.Lock()
	defer t.txMu.Unlock()
	frame, _, err := t.ch.SealFrame(frameType, payload)
	if err != nil {
		return err
	}
	_, err = t.rwc.Write(frame)
	return err
}

// ReadFrame reads, verifies replay protection, and decrypts the next frame.
func (t *FramedTransport) ReadFrame() (byte, uint64, []byte, error) {
	t.rxMu.Lock()
	defer t.rxMu.Unlock()
	var hdr [WireFrameHeaderSize]byte
	if _, err := io.ReadFull(t.rwc, hdr[:]); err != nil {
		return 0, 0, nil, err
	}
	frameType := hdr[0]
	seq := binary.BigEndian.Uint64(hdr[1:9])
	bodyLen := binary.BigEndian.Uint32(hdr[9:13])
	if bodyLen > MaxFramePayloadSize+chacha20poly1305.Overhead {
		return 0, seq, nil, ErrFrameTooLarge
	}
	body := make([]byte, bodyLen)
	if _, err := io.ReadFull(t.rwc, body); err != nil {
		return 0, seq, nil, err
	}
	return t.ch.openParts(frameType, seq, body)
}

// Close closes the underlying transport.
func (t *FramedTransport) Close() error {
	return t.rwc.Close()
}
