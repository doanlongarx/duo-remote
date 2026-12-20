package vpsrelay

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"io"
	"net/netip"
	"sync"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
)

const (
	defaultCookieRotation = 2 * time.Minute
	maxTrackedIPs         = 4096
)

// CookieManager issues and verifies WireGuard-style stateless anti-DDoS cookies bound to (srcIP, hostNonce).
// Secrets rotate every 2 minutes while accepting the previous epoch for seamless boundary transitions.
type CookieManager struct {
	mu           sync.Mutex
	curSecret    [32]byte
	prevSecret   [32]byte
	rotatedAt    time.Time
	rotationFreq time.Duration
	nowFn        func() time.Time
}

// NewCookieManager initializes a CookieManager with cryptographically random secrets.
func NewCookieManager() (*CookieManager, error) {
	cm := &CookieManager{
		rotationFreq: defaultCookieRotation,
		nowFn:        time.Now,
	}
	if _, err := io.ReadFull(rand.Reader, cm.curSecret[:]); err != nil {
		return nil, err
	}
	if _, err := io.ReadFull(rand.Reader, cm.prevSecret[:]); err != nil {
		return nil, err
	}
	cm.rotatedAt = cm.nowFn()
	return cm, nil
}

func (cm *CookieManager) maybeRotateLocked(now time.Time) {
	if now.Sub(cm.rotatedAt) < cm.rotationFreq {
		return
	}
	cm.prevSecret = cm.curSecret
	_, _ = io.ReadFull(rand.Reader, cm.curSecret[:])
	cm.rotatedAt = now
}

func computeCookie(secret [32]byte, srcIP netip.Addr, hostNonce [striping.NonceSize]byte) [striping.CookieSize]byte {
	mac := hmac.New(sha256.New, secret[:])
	mac.Write([]byte("duo-vps-cookie-v2|"))
	b := srcIP.Unmap().AsSlice()
	mac.Write(b)
	mac.Write(hostNonce[:])
	var out [striping.CookieSize]byte
	copy(out[:], mac.Sum(nil)[:striping.CookieSize])
	return out
}

// Issue returns the current 16-byte cookie for (srcIP, hostNonce).
func (cm *CookieManager) Issue(srcIP netip.Addr, hostNonce [striping.NonceSize]byte) [striping.CookieSize]byte {
	cm.mu.Lock()
	defer cm.mu.Unlock()
	cm.maybeRotateLocked(cm.nowFn())
	return computeCookie(cm.curSecret, srcIP, hostNonce)
}

// Verify checks got against both the current and previous cookie secrets in constant time.
func (cm *CookieManager) Verify(srcIP netip.Addr, hostNonce [striping.NonceSize]byte, got [striping.CookieSize]byte) bool {
	var zero [striping.CookieSize]byte
	if hmac.Equal(got[:], zero[:]) {
		return false
	}
	cm.mu.Lock()
	cm.maybeRotateLocked(cm.nowFn())
	cur := cm.curSecret
	prev := cm.prevSecret
	cm.mu.Unlock()

	wantCur := computeCookie(cur, srcIP, hostNonce)
	if hmac.Equal(wantCur[:], got[:]) {
		return true
	}
	wantPrev := computeCookie(prev, srcIP, hostNonce)
	return hmac.Equal(wantPrev[:], got[:])
}

type ipBucket struct {
	tokens   float64
	lastSeen time.Time
}

// IPRateLimiter enforces a per-source-IP token bucket on handshake packets to prevent CPU/amplification floods.
type IPRateLimiter struct {
	mu      sync.Mutex
	burst   float64
	rateSec float64
	buckets map[netip.Addr]*ipBucket
	nowFn   func() time.Time
}

// NewIPRateLimiter constructs a per-IP token-bucket limiter.
func NewIPRateLimiter(burst int, ratePerSec float64) *IPRateLimiter {
	if burst <= 0 {
		burst = 20
	}
	if ratePerSec <= 0 {
		ratePerSec = 5
	}
	return &IPRateLimiter{
		burst:   float64(burst),
		rateSec: ratePerSec,
		buckets: make(map[netip.Addr]*ipBucket),
		nowFn:   time.Now,
	}
}

// Allow consumes 1 token for ip and returns true if permitted, or false if rate-limited.
func (l *IPRateLimiter) Allow(ip netip.Addr) bool {
	ip = ip.Unmap()
	now := l.nowFn()

	l.mu.Lock()
	defer l.mu.Unlock()

	if len(l.buckets) >= maxTrackedIPs {
		for k, b := range l.buckets {
			if now.Sub(b.lastSeen) > 2*time.Minute {
				delete(l.buckets, k)
			}
		}
		if len(l.buckets) >= maxTrackedIPs {
			return false
		}
	}

	b, ok := l.buckets[ip]
	if !ok {
		b = &ipBucket{tokens: l.burst, lastSeen: now}
		l.buckets[ip] = b
	} else {
		elapsed := now.Sub(b.lastSeen).Seconds()
		if elapsed > 0 {
			b.tokens += elapsed * l.rateSec
			if b.tokens > l.burst {
				b.tokens = l.burst
			}
		}
		b.lastSeen = now
	}

	if b.tokens < 1.0 {
		return false
	}
	b.tokens -= 1.0
	return true
}
