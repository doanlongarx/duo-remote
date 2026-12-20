package tunnel

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"sync"
	"sync/atomic"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
)

const (
	FrameStreamOpen  byte = 0x01
	FrameStreamData  byte = 0x02
	FrameStreamClose byte = 0x03
	FrameControl     byte = 0x04
	FramePing        byte = 0x05
	FramePong        byte = 0x06
	FrameStreamFin   byte = 0x07

	maxMuxChunk = 32 * 1024
)

var (
	ErrSessionClosed = errors.New("tunnel: mux session closed")
	ErrStreamClosed  = errors.New("tunnel: stream closed")
)

// MuxSession multiplexes control messages and unlimited concurrent bidirectional data streams
// over a single HKDF-AEAD-authenticated Worker->Host connection.
type MuxSession struct {
	transport  *duocrypto.FramedTransport
	isHost     bool
	nextID     atomic.Uint32

	mu         sync.Mutex
	streams    map[uint32]*MuxStream
	closed     bool

	acceptCh   chan *MuxStream
	controlCh  chan []byte
	doneCh     chan struct{}
	closeOnce  sync.Once
}

// NewMuxSession starts the background AEAD frame demux loop on top of FramedTransport.
func NewMuxSession(transport *duocrypto.FramedTransport, isHost bool) *MuxSession {
	s := &MuxSession{
		transport: transport,
		isHost:    isHost,
		streams:   make(map[uint32]*MuxStream),
		acceptCh:  make(chan *MuxStream, 64),
		controlCh: make(chan []byte, 32),
		doneCh:    make(chan struct{}),
	}
	if isHost {
		s.nextID.Store(1) // Host opens odd stream IDs: 1, 3, 5...
	} else {
		s.nextID.Store(2) // Worker opens even stream IDs: 2, 4, 6...
	}
	go s.readLoop()
	return s
}

// OpenStream opens a new multiplexed bidirectional stream over the AEAD tunnel.
func (s *MuxSession) OpenStream() (*MuxStream, error) {
	id := s.nextID.Add(2) - 2
	st := newMuxStream(s, id)

	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return nil, ErrSessionClosed
	}
	s.streams[id] = st
	s.mu.Unlock()

	var payload [4]byte
	binary.BigEndian.PutUint32(payload[:], id)
	if err := s.transport.WriteFrame(FrameStreamOpen, payload[:]); err != nil {
		s.removeStream(id)
		return nil, err
	}
	return st, nil
}

// AcceptStream waits for a peer-opened multiplexed stream.
func (s *MuxSession) AcceptStream(ctx context.Context) (*MuxStream, error) {
	select {
	case st := <-s.acceptCh:
		return st, nil
	case <-s.doneCh:
		return nil, ErrSessionClosed
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

// SendControl sends an AEAD-encrypted control JSON message over the shared tunnel.
func (s *MuxSession) SendControl(msg []byte) error {
	select {
	case <-s.doneCh:
		return ErrSessionClosed
	default:
	}
	return s.transport.WriteFrame(FrameControl, msg)
}

// ControlMessages returns a channel of incoming encrypted control messages.
func (s *MuxSession) ControlMessages() <-chan []byte {
	return s.controlCh
}

// Done closes when the underlying tunnel disconnects.
func (s *MuxSession) Done() <-chan struct{} {
	return s.doneCh
}

// Close closes the mux session and all active streams.
func (s *MuxSession) Close() error {
	var err error
	s.closeOnce.Do(func() {
		s.mu.Lock()
		s.closed = true
		for _, st := range s.streams {
			st.closeRemote()
		}
		s.streams = make(map[uint32]*MuxStream)
		s.mu.Unlock()
		close(s.doneCh)
		err = s.transport.Close()
	})
	return err
}

func (s *MuxSession) removeStream(id uint32) {
	s.mu.Lock()
	delete(s.streams, id)
	s.mu.Unlock()
}

func (s *MuxSession) readLoop() {
	defer s.Close()
	for {
		ft, _, payload, err := s.transport.ReadFrame()
		if err != nil {
			return
		}
		switch ft {
		case FrameStreamOpen:
			if len(payload) < 4 {
				continue
			}
			id := binary.BigEndian.Uint32(payload[0:4])
			st := newMuxStream(s, id)
			s.mu.Lock()
			if s.closed {
				s.mu.Unlock()
				return
			}
			s.streams[id] = st
			s.mu.Unlock()
			select {
			case s.acceptCh <- st:
			case <-s.doneCh:
				return
			}

		case FrameStreamData:
			if len(payload) < 4 {
				continue
			}
			id := binary.BigEndian.Uint32(payload[0:4])
			data := payload[4:]
			s.mu.Lock()
			st := s.streams[id]
			s.mu.Unlock()
			if st != nil {
				st.pushData(data)
			}

		case FrameStreamFin:
			if len(payload) < 4 {
				continue
			}
			id := binary.BigEndian.Uint32(payload[0:4])
			s.mu.Lock()
			st := s.streams[id]
			s.mu.Unlock()
			if st != nil {
				st.closeRemote()
			}

		case FrameStreamClose:
			if len(payload) < 4 {
				continue
			}
			id := binary.BigEndian.Uint32(payload[0:4])
			s.mu.Lock()
			st := s.streams[id]
			delete(s.streams, id)
			s.mu.Unlock()
			if st != nil {
				st.closeRemote()
			}

		case FrameControl:
			cp := append([]byte(nil), payload...)
			select {
			case s.controlCh <- cp:
			default:
			}

		case FramePing:
			_ = s.transport.WriteFrame(FramePong, payload)

		case FramePong:
			// heartbeat ack
		}
	}
}

// MuxStream implements io.ReadWriteCloser over one logical stream inside MuxSession.
type MuxStream struct {
	session    *MuxSession
	id         uint32

	readMu     sync.Mutex
	readCond   *sync.Cond
	readBuf    []byte
	remoteEOF  bool
	localClose bool
	writeClose bool
	closeOnce  sync.Once
	finOnce    sync.Once
}

func newMuxStream(sess *MuxSession, id uint32) *MuxStream {
	st := &MuxStream{session: sess, id: id}
	st.readCond = sync.NewCond(&st.readMu)
	return st
}

// ID returns the stream identifier.
func (st *MuxStream) ID() uint32 {
	return st.id
}

func (st *MuxStream) pushData(data []byte) {
	if len(data) == 0 {
		return
	}
	st.readMu.Lock()
	if !st.localClose && !st.remoteEOF {
		st.readBuf = append(st.readBuf, data...)
		st.readCond.Signal()
	}
	st.readMu.Unlock()
}

func (st *MuxStream) closeRemote() {
	st.readMu.Lock()
	st.remoteEOF = true
	st.readCond.Broadcast()
	st.readMu.Unlock()
}

func (st *MuxStream) Read(p []byte) (int, error) {
	st.readMu.Lock()
	defer st.readMu.Unlock()
	for len(st.readBuf) == 0 {
		if st.localClose {
			return 0, ErrStreamClosed
		}
		if st.remoteEOF {
			return 0, io.EOF
		}
		st.readCond.Wait()
	}
	n := copy(p, st.readBuf)
	st.readBuf = st.readBuf[n:]
	return n, nil
}

func (st *MuxStream) Write(p []byte) (int, error) {
	st.readMu.Lock()
	closed := st.localClose || st.writeClose
	st.readMu.Unlock()
	if closed {
		return 0, ErrStreamClosed
	}

	written := 0
	for len(p) > 0 {
		chunk := p
		if len(chunk) > maxMuxChunk {
			chunk = p[:maxMuxChunk]
		}
		buf := make([]byte, 4+len(chunk))
		binary.BigEndian.PutUint32(buf[0:4], st.id)
		copy(buf[4:], chunk)
		if err := st.session.transport.WriteFrame(FrameStreamData, buf); err != nil {
			return written, err
		}
		written += len(chunk)
		p = p[len(chunk):]
	}
	return written, nil
}

// CloseWrite sends TCP-style half-close FIN so remote reads see io.EOF while preserving inbound reads.
func (st *MuxStream) CloseWrite() error {
	var err error
	st.finOnce.Do(func() {
		st.readMu.Lock()
		st.writeClose = true
		st.readMu.Unlock()

		var payload [4]byte
		binary.BigEndian.PutUint32(payload[:], st.id)
		err = st.session.transport.WriteFrame(FrameStreamFin, payload[:])
	})
	return err
}

func (st *MuxStream) Close() error {
	st.closeOnce.Do(func() {
		st.readMu.Lock()
		st.localClose = true
		st.readCond.Broadcast()
		st.readMu.Unlock()

		st.session.removeStream(st.id)
		var payload [4]byte
		binary.BigEndian.PutUint32(payload[:], st.id)
		_ = st.session.transport.WriteFrame(FrameStreamClose, payload[:])
	})
	return nil
}
