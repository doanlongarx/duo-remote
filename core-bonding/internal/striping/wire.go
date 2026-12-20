package striping

import (
	"encoding/binary"
	"errors"
	"fmt"
)

const (
	// WireVersion is the Phase 2 encrypted UDP striping protocol version.
	WireVersion uint8 = 2

	// Wire packet flags (1-byte bitfield).
	FlagData      uint8 = 1 << 0 // Encrypted raw IPv4 payload packet
	FlagKeepalive uint8 = 1 << 1 // Per-path liveness / RTT probe
	FlagControl   uint8 = 1 << 2 // Handshake / control message
	FlagFEC       uint8 = 1 << 3 // Optional XOR-FEC parity packet (off by default)

	validFlagsMask uint8 = FlagData | FlagKeepalive | FlagControl | FlagFEC

	// Wire layout byte sizes:
	//   [1B Version=2 | 1B Flags | 2B PathID]
	//   [8B SessionID]
	//   [8B GlobalSeq]
	//   [16B Poly1305 Tag]
	//   [Ciphertext (Raw IPv4 Packet)]
	HeaderSize    = 20
	TagSize       = 16
	TotalOverhead = HeaderSize + TagSize // 36 bytes

	// Byte offsets within the fixed wire header.
	offVersion   = 0
	offFlags     = 1
	offPathID    = 2
	offSessionID = 4
	offGlobalSeq = 12
	offTag       = HeaderSize
	offPayload   = TotalOverhead
)

var (
	ErrPacketTooShort  = errors.New("striping: packet shorter than required size")
	ErrInvalidVersion  = errors.New("striping: unsupported wire version")
	ErrInvalidFlags    = errors.New("striping: invalid or unknown wire flags")
	ErrPayloadTooLarge = errors.New("striping: payload exceeds maximum supported MTU")
)

// MaxCiphertextSize bounds a single UDP datagram payload safely below Ethernet MTU.
// Derived from typical 1500B path MTU minus IPv4(20) + UDP(8) + TotalOverhead(36) = 1436.
const MaxCiphertextSize = 1436

// Header represents the 20-byte plaintext framing header carried before the 16-byte Poly1305 tag.
// GlobalSeq doubles as the reordering sequence number and AEAD nonce / replay window counter.
type Header struct {
	Version   uint8
	Flags     uint8
	PathID    uint16
	SessionID uint64
	GlobalSeq uint64
}

// Frame represents a complete wire packet with header, 16-byte Poly1305 tag, and ciphertext body.
type Frame struct {
	Header     Header
	Tag        [TagSize]byte
	Ciphertext []byte
}

// NewHeader constructs a Header with WireVersion pre-populated.
func NewHeader(flags uint8, pathID uint16, sessionID, globalSeq uint64) Header {
	return Header{
		Version:   WireVersion,
		Flags:     flags,
		PathID:    pathID,
		SessionID: sessionID,
		GlobalSeq: globalSeq,
	}
}

// HasFlag reports whether all bits in mask are set on the header.
func (h Header) HasFlag(mask uint8) bool {
	return h.Flags&mask == mask
}

// Validate checks that header version and flag bits conform to the Phase 2 wire format.
func (h Header) Validate() error {
	if h.Version != WireVersion {
		return fmt.Errorf("%w: got %d, want %d", ErrInvalidVersion, h.Version, WireVersion)
	}
	if h.Flags == 0 || (h.Flags&^validFlagsMask) != 0 {
		return fmt.Errorf("%w: 0x%02x", ErrInvalidFlags, h.Flags)
	}
	return nil
}

// EncodeHeader serializes h into dst[0:HeaderSize] using big-endian network byte order.
func EncodeHeader(dst []byte, h Header) error {
	if len(dst) < HeaderSize {
		return fmt.Errorf("%w: header buffer len=%d, need %d", ErrPacketTooShort, len(dst), HeaderSize)
	}
	if err := h.Validate(); err != nil {
		return err
	}
	dst[offVersion] = h.Version
	dst[offFlags] = h.Flags
	binary.BigEndian.PutUint16(dst[offPathID:offSessionID], h.PathID)
	binary.BigEndian.PutUint64(dst[offSessionID:offGlobalSeq], h.SessionID)
	binary.BigEndian.PutUint64(dst[offGlobalSeq:offTag], h.GlobalSeq)
	return nil
}

// DecodeHeader parses and validates the 20-byte header from src.
func DecodeHeader(src []byte) (Header, error) {
	if len(src) < HeaderSize {
		return Header{}, fmt.Errorf("%w: header len=%d, need %d", ErrPacketTooShort, len(src), HeaderSize)
	}
	h := Header{
		Version:   src[offVersion],
		Flags:     src[offFlags],
		PathID:    binary.BigEndian.Uint16(src[offPathID:offSessionID]),
		SessionID: binary.BigEndian.Uint64(src[offSessionID:offGlobalSeq]),
		GlobalSeq: binary.BigEndian.Uint64(src[offGlobalSeq:offTag]),
	}
	if err := h.Validate(); err != nil {
		return Header{}, err
	}
	return h, nil
}

// MarshalFrame encodes header + 16-byte Poly1305 tag + ciphertext into a single UDP datagram slice.
func MarshalFrame(h Header, tag [TagSize]byte, ciphertext []byte) ([]byte, error) {
	if len(ciphertext) > MaxCiphertextSize {
		return nil, fmt.Errorf("%w: len=%d, max=%d", ErrPayloadTooLarge, len(ciphertext), MaxCiphertextSize)
	}
	out := make([]byte, TotalOverhead+len(ciphertext))
	if err := EncodeHeader(out[:HeaderSize], h); err != nil {
		return nil, err
	}
	copy(out[offTag:offPayload], tag[:])
	copy(out[offPayload:], ciphertext)
	return out, nil
}

// UnmarshalFrame validates and decodes a wire packet into a Frame with an owned ciphertext copy.
func UnmarshalFrame(packet []byte) (Frame, error) {
	if len(packet) < TotalOverhead {
		return Frame{}, fmt.Errorf("%w: frame len=%d, need at least %d", ErrPacketTooShort, len(packet), TotalOverhead)
	}
	h, err := DecodeHeader(packet[:HeaderSize])
	if err != nil {
		return Frame{}, err
	}
	var f Frame
	f.Header = h
	copy(f.Tag[:], packet[offTag:offPayload])
	payloadLen := len(packet) - offPayload
	if payloadLen > MaxCiphertextSize {
		return Frame{}, fmt.Errorf("%w: len=%d, max=%d", ErrPayloadTooLarge, payloadLen, MaxCiphertextSize)
	}
	if payloadLen > 0 {
		f.Ciphertext = make([]byte, payloadLen)
		copy(f.Ciphertext, packet[offPayload:])
	}
	return f, nil
}
