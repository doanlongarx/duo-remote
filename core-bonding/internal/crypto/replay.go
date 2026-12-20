package crypto

import (
	"errors"
	"sync"
)

const (
	// ReplayWindowSize is the number of sequence numbers tracked in the sliding window (RFC 6479).
	ReplayWindowSize = 1024
	replayWords      = ReplayWindowSize / 64
)

var (
	ErrReplayZero      = errors.New("replay: sequence number 0 is invalid")
	ErrReplayTooOld    = errors.New("replay: sequence number outside sliding window")
	ErrReplayDuplicate = errors.New("replay: duplicate sequence number detected")
)

// ReplayWindow tracks accepted 64-bit packet sequence numbers with a 1024-bit sliding bitmap.
// Callers MUST call Check(seq) before AEAD Open and Commit(seq) ONLY after AEAD authentication succeeds.
type ReplayWindow struct {
	mu     sync.Mutex
	maxSeq uint64
	bitmap [replayWords]uint64
}

// NewReplayWindow creates a fresh sliding replay protection window.
func NewReplayWindow() *ReplayWindow {
	return &ReplayWindow{}
}

// Check verifies whether seq is eligible (non-zero, not too old, not already seen) without mutating state.
func (w *ReplayWindow) Check(seq uint64) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.checkLocked(seq)
}

// Commit marks seq as seen after AEAD verification succeeds, advancing the window if needed.
func (w *ReplayWindow) Commit(seq uint64) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if err := w.checkLocked(seq); err != nil {
		return err
	}
	if seq > w.maxSeq {
		shift := seq - w.maxSeq
		if shift >= ReplayWindowSize {
			for i := range w.bitmap {
				w.bitmap[i] = 0
			}
		} else {
			w.shiftBitmapLocked(shift)
		}
		w.maxSeq = seq
		w.bitmap[0] |= 1
		return nil
	}
	diff := w.maxSeq - seq
	w.bitmap[diff/64] |= uint64(1) << (diff % 64)
	return nil
}

func (w *ReplayWindow) checkLocked(seq uint64) error {
	if seq == 0 {
		return ErrReplayZero
	}
	if seq > w.maxSeq {
		return nil
	}
	diff := w.maxSeq - seq
	if diff >= ReplayWindowSize {
		return ErrReplayTooOld
	}
	if (w.bitmap[diff/64] & (uint64(1) << (diff % 64))) != 0 {
		return ErrReplayDuplicate
	}
	return nil
}

func (w *ReplayWindow) shiftBitmapLocked(shift uint64) {
	wordShift := int(shift / 64)
	bitShift := uint(shift % 64)
	if wordShift > 0 {
		for i := replayWords - 1; i >= wordShift; i-- {
			w.bitmap[i] = w.bitmap[i-wordShift]
		}
		for i := wordShift - 1; i >= 0; i-- {
			w.bitmap[i] = 0
		}
	}
	if bitShift > 0 {
		for i := replayWords - 1; i > 0; i-- {
			w.bitmap[i] = (w.bitmap[i] << bitShift) | (w.bitmap[i-1] >> (64 - bitShift))
		}
		w.bitmap[0] <<= bitShift
	}
}
