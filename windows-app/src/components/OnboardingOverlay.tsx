import React, { useEffect, useRef, useState } from 'react';
import { ArrowLeft, ArrowRight, Check, Globe, Keyboard, X } from 'lucide-react';
import { AppLangPref, DuoStrings, LANG_OPTIONS } from '../i18n';
import { CustomKeyBinding, KvmKeymapGuide } from './KvmKeymapGuide';

interface OnboardingOverlayProps {
  t: DuoStrings;
  langPref: AppLangPref;
  initialStep?: number;
  customKeys?: Record<string, CustomKeyBinding>;
  learningSlot?: string;
  peerConnected?: boolean;
  onStartLearnDpad?: (slot: string) => void;
  onAssignPreset?: (slot: string, kind: string, action: string, label: string) => void;
  onChangeLang: (pref: AppLangPref) => void;
  onClose: () => void;
}

function StepIllustration({ step }: { step: number }) {
  if (step === 0) {
    // Slide 1: 1-Tap Pairing (Overlapping PC + Android Circles + Signal Arcs)
    return (
      <svg viewBox="0 0 360 220" width="100%" height="100%" aria-hidden="true">
        <defs>
          <radialGradient id="duoPearl1" cx="25%" cy="22%" r="78%">
            <stop offset="0%" stopColor="#8E8B85" />
            <stop offset="28%" stopColor="#DAD7D1" />
            <stop offset="65%" stopColor="#F5F3EF" />
            <stop offset="100%" stopColor="#FFFFFF" />
          </radialGradient>
        </defs>
        <rect x="0" y="0" width="360" height="220" rx="20" fill="#F6F4F0" />
        {/* Dashed link orbit */}
        <circle cx="180" cy="110" r="88" fill="none" stroke="#E4E0D8" strokeWidth="1.5" strokeDasharray="4 6" />
        {/* Dark PC Circle */}
        <circle cx="132" cy="108" r="68" fill="#0A0A0A" />
        {/* Laptop icon inside dark circle */}
        <rect x="104" y="86" width="56" height="36" rx="5" fill="none" stroke="#FFFFFF" strokeWidth="2.2" />
        <line x1="96" y1="128" x2="168" y2="128" stroke="#FFFFFF" strokeWidth="2.6" strokeLinecap="round" />
        <circle cx="132" cy="104" r="4" fill="#D95D24" />
        {/* Pearlescent Android Circle */}
        <circle cx="228" cy="112" r="68" fill="url(#duoPearl1)" stroke="#E4E0D8" strokeWidth="1.5" />
        {/* Phone/Hub icon inside light circle */}
        <rect x="210" y="80" width="36" height="62" rx="7" fill="none" stroke="#0A0A0A" strokeWidth="2.2" />
        <line x1="222" y1="134" x2="234" y2="134" stroke="#0A0A0A" strokeWidth="2" strokeLinecap="round" />
        <circle cx="228" cy="108" r="5" fill="#D95D24" />
        {/* Terracotta 0ms bidirectional spark in center */}
        <circle cx="180" cy="110" r="14" fill="#D95D24" />
        <path d="M174 107 L186 107 M182 103 L186 107 L182 111 M186 114 L174 114 M178 110 L174 114 L178 118" stroke="#FFFFFF" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" fill="none" />
      </svg>
    );
  }

  if (step === 1) {
    // Slide 2: Bidirectional Control & Extended Multi-Display (#1 + #2 + #3 + Rotate 90°)
    return (
      <svg viewBox="0 0 360 220" width="100%" height="100%" aria-hidden="true">
        <rect x="0" y="0" width="360" height="220" rx="20" fill="#F6F4F0" />
        {/* Monitor #1 (Primary Dark) */}
        <rect x="28" y="48" width="144" height="96" rx="12" fill="#0A0A0A" />
        <text x="42" y="72" fill="#D95D24" fontSize="10" fontWeight="700" fontFamily="monospace">#1 PRIMARY</text>
        <rect x="42" y="84" width="66" height="8" rx="4" fill="#333333" />
        <rect x="42" y="98" width="104" height="8" rx="4" fill="#262626" />
        <rect x="42" y="112" width="82" height="8" rx="4" fill="#262626" />
        <rect x="86" y="144" width="28" height="10" rx="2" fill="#0A0A0A" />
        <line x1="70" y1="158" x2="130" y2="158" stroke="#0A0A0A" strokeWidth="3" strokeLinecap="round" />

        {/* Extended Monitor #2 */}
        <rect x="188" y="56" width="84" height="88" rx="12" fill="#FFFFFF" stroke="#0A0A0A" strokeWidth="2" />
        <text x="199" y="77" fill="#0A0A0A" fontSize="10" fontWeight="700" fontFamily="monospace">#2 EXT</text>
        <circle cx="230" cy="108" r="14" fill="rgba(217,93,36,0.16)" />
        <circle cx="230" cy="108" r="5" fill="#D95D24" />

        {/* Extended Monitor #3 (Portrait / Rotated 90°) */}
        <rect x="284" y="42" width="52" height="102" rx="11" fill="#FFFFFF" stroke="#CFC9BE" strokeWidth="2" />
        <text x="294" y="64" fill="#D95D24" fontSize="10" fontWeight="700" fontFamily="monospace">#3</text>
        <path d="M300 96 A12 12 0 1 1 312 108" fill="none" stroke="#0A0A0A" strokeWidth="2" strokeLinecap="round" />
        <path d="M312 102 L312 109 L305 109" fill="none" stroke="#0A0A0A" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />

        {/* Seamless drag path arrow across #1 -> #2 -> #3 */}
        <path d="M150 108 L212 108" stroke="#D95D24" strokeWidth="2.4" strokeDasharray="4 4" />
        <polygon points="212,103 221,108 212,113" fill="#D95D24" />
        <text x="180" y="186" textAnchor="middle" fill="#5F5C57" fontSize="11" fontWeight="600">Touch · Mouse · D-Pad · 90° Rotate</text>
      </svg>
    );
  }

  if (step === 2) {
    // Slide 3: Hi-Res DSD/FLAC Pre-Cache Multi-Room Sync + Files
    return (
      <svg viewBox="0 0 360 220" width="100%" height="100%" aria-hidden="true">
        <rect x="0" y="0" width="360" height="220" rx="20" fill="#F6F4F0" />
        {/* Master Vinyl / Hi-Res Disc */}
        <circle cx="106" cy="110" r="64" fill="#0A0A0A" />
        <circle cx="106" cy="110" r="46" fill="none" stroke="rgba(255,255,255,0.16)" strokeWidth="1.5" />
        <circle cx="106" cy="110" r="30" fill="none" stroke="rgba(255,255,255,0.2)" strokeWidth="1.5" />
        <circle cx="106" cy="110" r="14" fill="#D95D24" />
        <circle cx="106" cy="110" r="4" fill="#0A0A0A" />
        <text x="106" y="192" textAnchor="middle" fill="#0A0A0A" fontSize="10.5" fontWeight="700" fontFamily="monospace">DSD512 · FLAC 24-BIT</text>

        {/* Synced Receiver Cards with 100% Pre-Cache bar */}
        <g>
          <path d="M174 96 C200 96 202 68 224 68" fill="none" stroke="#D95D24" strokeWidth="2.2" />
          <path d="M174 124 C200 124 202 150 224 150" fill="none" stroke="#D95D24" strokeWidth="2.2" />

          <rect x="226" y="42" width="108" height="52" rx="12" fill="#FFFFFF" stroke="#E4E0D8" strokeWidth="1.5" />
          <text x="238" y="61" fill="#0A0A0A" fontSize="10.5" fontWeight="700">Device #1</text>
          <text x="322" y="61" textAnchor="end" fill="#D95D24" fontSize="9.5" fontWeight="700" fontFamily="monospace">100%</text>
          <rect x="238" y="72" width="84" height="6" rx="3" fill="#EEEBE5" />
          <rect x="238" y="72" width="84" height="6" rx="3" fill="#D95D24" />

          <rect x="226" y="124" width="108" height="52" rx="12" fill="#FFFFFF" stroke="#E4E0D8" strokeWidth="1.5" />
          <text x="238" y="143" fill="#0A0A0A" fontSize="10.5" fontWeight="700">Device #2</text>
          <text x="322" y="143" textAnchor="end" fill="#D95D24" fontSize="9.5" fontWeight="700" fontFamily="monospace">100%</text>
          <rect x="238" y="154" width="84" height="6" rx="3" fill="#EEEBE5" />
          <rect x="238" y="154" width="84" height="6" rx="3" fill="#0A0A0A" />
        </g>
      </svg>
    );
  }

  // Slide 4: Hardware Network Bonding Mesh
  return (
    <svg viewBox="0 0 360 220" width="100%" height="100%" aria-hidden="true">
      <rect x="0" y="0" width="360" height="220" rx="20" fill="#F6F4F0" />
      {/* Helper nodes on left */}
      <rect x="24" y="38" width="96" height="46" rx="12" fill="#FFFFFF" stroke="#E4E0D8" strokeWidth="1.5" />
      <text x="36" y="58" fill="#0A0A0A" fontSize="10.5" fontWeight="700">Helper #2</text>
      <text x="36" y="73" fill="#D95D24" fontSize="9.5" fontWeight="600" fontFamily="monospace">5G + Wi-Fi</text>

      <rect x="24" y="136" width="96" height="46" rx="12" fill="#FFFFFF" stroke="#E4E0D8" strokeWidth="1.5" />
      <text x="36" y="156" fill="#0A0A0A" fontSize="10.5" fontWeight="700">Helper #3</text>
      <text x="36" y="171" fill="#D95D24" fontSize="9.5" fontWeight="600" fontFamily="monospace">5G + LAN</text>

      {/* Bonding Streams into Primary */}
      <path d="M122 61 C170 61 174 102 214 102" fill="none" stroke="#D95D24" strokeWidth="3" strokeLinecap="round" />
      <path d="M122 159 C170 159 174 118 214 118" fill="none" stroke="#0A0A0A" strokeWidth="3" strokeLinecap="round" />
      <circle cx="174" cy="110" r="14" fill="#FFFFFF" stroke="#D95D24" strokeWidth="2" />
      <text x="174" y="114" textAnchor="middle" fill="#D95D24" fontSize="13" fontWeight="800">+</text>

      {/* Primary Node on right */}
      <circle cx="276" cy="110" r="58" fill="#0A0A0A" />
      <text x="276" y="96" textAnchor="middle" fill="#D95D24" fontSize="9.5" fontWeight="700" fontFamily="monospace">PRIMARY</text>
      <text x="276" y="118" textAnchor="middle" fill="#FFFFFF" fontSize="18" fontWeight="800">MAX</text>
      <text x="276" y="135" textAnchor="middle" fill="#A5A29C" fontSize="10" fontFamily="monospace">BONDED SPEED</text>
    </svg>
  );
}

export const OnboardingOverlay: React.FC<OnboardingOverlayProps> = ({
  t,
  langPref,
  initialStep = 0,
  customKeys,
  learningSlot,
  peerConnected,
  onStartLearnDpad,
  onAssignPreset,
  onChangeLang,
  onClose,
}) => {
  const [step, setStep] = useState(initialStep);

  const slides = [
    {
      num: '01',
      tag: t.guideStep1Tag,
      title: t.guideStep1Title,
      desc: t.guideStep1Desc,
      badges: t.guideStep1Badges,
    },
    {
      num: '02',
      tag: t.guideStep2Tag,
      title: t.guideStep2Title,
      desc: t.guideStep2Desc,
      badges: t.guideStep2Badges,
    },
    {
      num: '03',
      tag: t.guideStep3Tag,
      title: t.guideStep3Title,
      desc: t.guideStep3Desc,
      badges: t.guideStep3Badges,
    },
    {
      num: '04',
      tag: t.guideStep4Tag,
      title: t.guideStep4Title,
      desc: t.guideStep4Desc,
      badges: t.guideStep4Badges,
    },
    {
      num: '05',
      tag: 'BƯỚC 05 · BÀN PHÍM & D-PAD',
      title: 'Phím D-Pad & Phím tắt PC → Android (F1–F12)',
      desc: 'Khi chuột sang màn phụ Android: phím mũi tên = D-Pad, Tab/Alt+Tab/Win+Tab = Đa nhiệm, PrtSc = Chụp màn hình, Ctrl+C/X/V/Z/S/N/O/P, Win+E/I, Alt+F4, F8–F12 = Tự học D-Pad.',
      badges: ['D-Pad · Đa nhiệm', 'Tổ hợp Windows', 'F8–F12 Tự học'],
    },
  ];

  const current = slides[step];
  const isLast = step === slides.length - 1;
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const nextBtnRef = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    nextBtnRef.current?.focus();
  }, []);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Tab' && dialogRef.current) {
        const focusables = Array.from(
          dialogRef.current.querySelectorAll<HTMLElement>('button, select, [href], [tabindex]:not([tabindex="-1"])')
        ).filter((el) => !el.hasAttribute('disabled'));
        if (focusables.length > 0) {
          const activeIdx = focusables.indexOf(document.activeElement as HTMLElement);
          const nextIdx = e.shiftKey
            ? (activeIdx <= 0 ? focusables.length - 1 : activeIdx - 1)
            : (activeIdx < 0 || activeIdx >= focusables.length - 1 ? 0 : activeIdx + 1);
          e.preventDefault();
          e.stopPropagation();
          focusables[nextIdx]?.focus();
        }
        return;
      }
      if (e.key === 'Escape') {
        e.preventDefault();
        e.stopPropagation();
        onClose();
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        e.stopPropagation();
        if (step < slides.length - 1) setStep((s) => s + 1);
        else onClose();
      } else if (e.key === 'ArrowLeft') {
        e.preventDefault();
        e.stopPropagation();
        setStep((s) => Math.max(0, s - 1));
      }
    };
    window.addEventListener('keydown', onKeyDown, true);
    return () => window.removeEventListener('keydown', onKeyDown, true);
  }, [step, slides.length, onClose]);

  return (
    <div
      ref={dialogRef}
      role="dialog"
      aria-modal="true"
      aria-label={t.guideKicker}
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 9999,
        background: 'rgba(11, 11, 11, 0.56)',
        backdropFilter: 'blur(10px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 24,
      }}
    >
      <div
        style={{
          width: '100%',
          maxWidth: 780,
          background: '#FFFFFF',
          borderRadius: 28,
          border: '1px solid #E4E0D8',
          boxShadow: '0 32px 90px rgba(0, 0, 0, 0.24)',
          overflow: 'hidden',
          display: 'flex',
          flexDirection: 'column',
        }}
      >
        {/* Top Bar: Kicker + Quick Language Switcher + Prominent Skip */}
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            padding: '18px 26px',
            borderBottom: '1px solid #E4E0D8',
            background: '#F6F4F0',
            gap: 12,
            flexWrap: 'wrap',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 14 }}>
            <div className="editorial-kicker">
              <span className="tri-left" />
              <span>{t.guideKicker}</span>
              <span className="tri-right" />
            </div>
            <div className="editorial-index">
              <span>{current.num}</span>
              <span className="rule" style={{ width: 28 }} />
              <span className="total">05</span>
            </div>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <button
              type="button"
              className={`btn-pill ${step === 4 ? 'btn-dark' : 'btn-light'}`}
              onClick={() => setStep((s) => (s === 4 ? 0 : 4))}
              style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
              title="Bản đồ phím D-Pad & F1–F12"
            >
              <Keyboard size={13} color={step === 4 ? '#D95D24' : '#5F5C57'} />
              <span>F1–F12</span>
            </button>
            <div
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                gap: 5,
                padding: '3px 8px',
                borderRadius: 999,
                background: '#FFFFFF',
                border: '1px solid #E4E0D8',
              }}
            >
              <Globe size={12} color="#5F5C57" />
              <select
                value={langPref}
                onChange={(e) => onChangeLang(e.target.value as AppLangPref)}
                aria-label={t.languageLabel}
                style={{
                  border: 'none',
                  background: 'transparent',
                  fontSize: 11.5,
                  fontWeight: 600,
                  color: '#0B0B0B',
                  outline: 'none',
                  cursor: 'pointer',
                }}
              >
                {LANG_OPTIONS.map((opt) => (
                  <option key={opt.code} value={opt.code}>
                    {opt.code === 'auto' ? t.autoSystem : `${opt.shortLabel} · ${opt.nativeLabel}`}
                  </option>
                ))}
              </select>
            </div>

            <button
              className="btn-pill btn-ghost"
              onClick={onClose}
              style={{ height: 32, padding: '0 14px', fontSize: 12 }}
              title={`${t.guideSkip} (Esc)`}
            >
              <span>{t.guideSkip}</span>
              <X size={13} />
            </button>
          </div>
        </div>

        {/* Visual Body: Slide 05 Keymap & F9-F12 Customizer OR Standard Visual Slide */}
        {step === 4 ? (
          <div style={{ padding: '20px 26px', maxHeight: '62vh', overflowY: 'auto' }}>
            <KvmKeymapGuide
              customKeys={customKeys}
              learningSlot={learningSlot}
              peerConnected={peerConnected}
              onStartLearnDpad={onStartLearnDpad}
              onAssignPreset={onAssignPreset}
            />
          </div>
        ) : (
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: 'minmax(280px, 1.05fr) 1fr',
              gap: 28,
              padding: '28px 28px 24px',
              alignItems: 'center',
            }}
          >
            <div
              style={{
                width: '100%',
                aspectRatio: '360 / 220',
                borderRadius: 20,
                overflow: 'hidden',
                border: '1px solid #E4E0D8',
              }}
            >
              <StepIllustration step={step} />
            </div>

            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div
                style={{
                  fontSize: 11,
                  fontWeight: 700,
                  letterSpacing: '0.12em',
                  color: '#D95D24',
                  fontFamily: 'var(--font-mono)',
                }}
              >
                {current.tag}
              </div>
              <h2
                style={{
                  margin: 0,
                  fontSize: 25,
                  lineHeight: 1.18,
                  fontWeight: 700,
                  letterSpacing: '-0.02em',
                  color: '#0B0B0B',
                }}
              >
                {current.title}
              </h2>
              <p
                style={{
                  margin: 0,
                  fontSize: 13.5,
                  lineHeight: 1.6,
                  color: '#5F5C57',
                }}
              >
                {current.desc}
              </p>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, marginTop: 4 }}>
                {current.badges.map((badge, idx) => (
                  <span
                    key={idx}
                    style={{
                      fontSize: 11.5,
                      fontWeight: 600,
                      padding: '5px 11px',
                      borderRadius: 999,
                      background: idx === 0 ? '#0B0B0B' : '#F6F4F0',
                      color: idx === 0 ? '#FFFFFF' : '#0B0B0B',
                      border: idx === 0 ? '1px solid #0B0B0B' : '1px solid #E4E0D8',
                    }}
                  >
                    {badge}
                  </span>
                ))}
              </div>
            </div>
          </div>
        )}

        {/* Footer: Interactive Progress Pills + Back / Next / Get Started */}
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            padding: '16px 28px 22px',
            borderTop: '1px solid #F0ECE4',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 7 }}>
            {slides.map((s, idx) => (
              <button
                key={s.num}
                onClick={() => setStep(idx)}
                aria-label={s.tag}
                style={{
                  width: idx === step ? 28 : 9,
                  height: 9,
                  borderRadius: 999,
                  border: 'none',
                  background: idx === step ? '#D95D24' : '#DDD8CE',
                  cursor: 'pointer',
                  transition: 'all 0.2s ease',
                  padding: 0,
                }}
              />
            ))}
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            {step > 0 && (
              <button
                className="btn-pill btn-light"
                onClick={() => setStep((s) => Math.max(0, s - 1))}
                style={{ height: 38 }}
              >
                <ArrowLeft size={14} />
                <span>{t.guideBack}</span>
              </button>
            )}
            <button
              ref={nextBtnRef}
              className={`btn-pill ${isLast ? 'btn-accent' : 'btn-dark'}`}
              onClick={() => (isLast ? onClose() : setStep((s) => s + 1))}
              style={{ height: 38, padding: '0 22px' }}
            >
              <span>{isLast ? t.guideStart : t.guideNext}</span>
              {isLast ? <Check size={15} /> : <ArrowRight size={15} />}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};
