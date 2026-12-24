import React from 'react';

export interface HoldTimerEntry {
  timer: number;
  repeater?: number;
  held: boolean;
}

export interface GridLayoutSpec {
  cols: number;
  rows: number;
}

/**
 * Computes the optimal (cols, rows) grid inside `(containerW, containerH)` that maximizes
 * total rendered video area across all active Android screen aspect ratios (auto-choosing
 * horizontal columns for portrait devices vs optimal vertical/2D splits for landscape).
 */
export function computeOptimalMultiGrid(
  containerW: number,
  containerH: number,
  aspects: number[]
): GridLayoutSpec {
  const n = aspects.length;
  if (n <= 1) return { cols: 1, rows: 1 };

  const W = Math.max(320, containerW);
  const H = Math.max(240, containerH);
  const TOP_BAR_H = 34;
  const GAP = 8;

  let bestCols = n;
  let bestRows = 1;
  let bestScore = -1;

  for (let cols = 1; cols <= n; cols++) {
    const rows = Math.ceil(n / cols);
    const cellW = Math.max(120, (W - GAP * (cols - 1)) / cols);
    const cellH = Math.max(120, (H - GAP * (rows - 1)) / rows);
    const usableH = Math.max(60, cellH - TOP_BAR_H);

    let totalArea = 0;
    for (let i = 0; i < n; i++) {
      const ar = Math.max(0.25, Math.min(4.0, aspects[i] || 1.5));
      const fitW = Math.min(cellW, usableH * ar);
      const fitH = fitW / ar;
      totalArea += fitW * fitH;
    }
    const wastedSlots = cols * rows - n;
    const score = totalArea - wastedSlots * 1500;
    if (score > bestScore) {
      bestScore = score;
      bestCols = cols;
      bestRows = rows;
    }
  }
  return { cols: bestCols, rows: bestRows };
}

export function getNormalizedCanvasCoords(
  el: HTMLCanvasElement | null,
  clientX: number,
  clientY: number
): { x: number; y: number } {
  if (!el) return { x: 0.5, y: 0.5 };
  const rect = el.getBoundingClientRect();
  let contentLeft = rect.left;
  let contentTop = rect.top;
  let contentW = Math.max(1, rect.width);
  let contentH = Math.max(1, rect.height);

  if (el.width > 0 && el.height > 0 && rect.width > 0 && rect.height > 0) {
    const srcAspect = el.width / el.height;
    const boxAspect = rect.width / rect.height;
    if (boxAspect > srcAspect) {
      contentW = rect.height * srcAspect;
      contentLeft = rect.left + (rect.width - contentW) / 2;
    } else {
      contentH = rect.width / srcAspect;
      contentTop = rect.top + (rect.height - contentH) / 2;
    }
  }

  const x = Math.max(0, Math.min(1, (clientX - contentLeft) / Math.max(1, contentW)));
  const y = Math.max(0, Math.min(1, (clientY - contentTop) / Math.max(1, contentH)));
  return { x, y };
}

export function handleAndroidKeyboardDown(
  ev: React.KeyboardEvent<HTMLElement>,
  sendToPeer: (msg: Record<string, unknown>) => void,
  holdTimers: Map<string, HoldTimerEntry>
): void {
  if (ev.key === 'Escape') {
    ev.preventDefault();
    if (!ev.repeat) sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'EscapeHomeOrRecentsClose' });
    return;
  }
  if (ev.key === 'Backspace') {
    ev.preventDefault();
    sendToPeer({ type: 'key', action: 'press', code: 'Backspace', key: 'Backspace' });
    return;
  }
  if (ev.key === 'Insert') {
    ev.preventDefault();
    sendToPeer({ type: 'android_action', action: 'back' });
    return;
  }
  if (ev.key === 'PrintScreen') {
    ev.preventDefault();
    sendToPeer({ type: 'key', action: 'press', code: 'PrintScreen', key: 'TakeScreenshot' });
    return;
  }
  if (ev.ctrlKey && !ev.altKey && !ev.metaKey) {
    const k = ev.key.toLowerCase();
    if (k === 'z' && ev.shiftKey) {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'Redo' });
      return;
    }
    if (k === 'v') {
      ev.preventDefault();
      const readClip = window.duo?.readClipboardText;
      if (readClip) {
        void readClip()
          .then((clipText) => {
            if (clipText) {
              sendToPeer({ type: 'clipboard_sync', text: clipText, origin: 'windows-host', ts: Date.now() });
            }
            sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'Paste', text: clipText || '' });
          })
          .catch(() => {
            sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'Paste' });
          });
      } else {
        sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'Paste' });
      }
      return;
    }
    const ctrlMap: Record<string, string> = {
      c: 'Copy',
      x: 'Cut',
      v: 'Paste',
      a: 'SelectAll',
      z: 'Undo',
      y: 'Redo',
      s: 'Save',
      n: 'New',
      o: 'OpenFile',
      p: 'Print',
    };
    if (ctrlMap[k]) {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: ev.code, key: ctrlMap[k] });
      return;
    }
  }
  if (ev.metaKey && !ev.ctrlKey && !ev.altKey) {
    const k = ev.key.toLowerCase();
    if (k === 'e') {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'OpenFilesManager' });
      return;
    }
    if (k === 'i') {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'OpenSettings' });
      return;
    }
    if (ev.key === 'Tab') {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: 'Tab', key: 'RecentsOpen' });
      return;
    }
  }
  if (ev.altKey && !ev.ctrlKey && !ev.metaKey) {
    if (ev.key === 'Tab') {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: 'Tab', key: 'RecentsOpen' });
      return;
    }
    if (ev.key === 'F4') {
      ev.preventDefault();
      sendToPeer({ type: 'key', action: 'press', code: 'F4', key: 'CloseCurrentApp' });
      return;
    }
  }
  if (ev.key === 'Meta') {
    ev.preventDefault();
    if (!ev.repeat) sendToPeer({ type: 'key', action: 'press', code: ev.code, key: 'VoiceAssist' });
    return;
  }
  if (ev.key === 'PageUp' || ev.key === 'PageDown') {
    ev.preventDefault();
    const mapKey = ev.key;
    if (holdTimers.has(mapKey)) return;
    const isPgUp = mapKey === 'PageUp';
    const entry: HoldTimerEntry = {
      held: false,
      timer: window.setTimeout(() => {
        entry.held = true;
        const seekKey = isPgUp ? 'MediaRewind' : 'MediaFastForward';
        sendToPeer({ type: 'key', action: 'repeat', code: mapKey, key: seekKey });
        entry.repeater = window.setInterval(() => {
          sendToPeer({ type: 'key', action: 'repeat', code: mapKey, key: seekKey });
        }, 220);
      }, 300),
    };
    holdTimers.set(mapKey, entry);
    return;
  }

  const androidSpecialMap: Record<string, string> = {
    Enter: 'DPadCenter',
    ArrowUp: 'DPadUp',
    ArrowDown: 'DPadDown',
    ArrowLeft: 'DPadLeft',
    ArrowRight: 'DPadRight',
    Home: 'MediaPlayPause',
    End: 'MediaStop',
    F1: 'VolumeMute',
    F2: 'VolumeDown',
    F3: 'VolumeUp',
    F4: 'MicMuteToggle',
    F5: 'BrightnessDown',
    F6: 'BrightnessUp',
    F7: 'ToggleAutoRotate',
    F8: 'F8',
    F9: 'F9',
    F10: 'F10',
    F11: 'F11',
    F12: 'F12',
    Tab: 'RecentsOpen',
    Delete: 'Delete',
  };
  const mappedAndroidKey = androidSpecialMap[ev.key];
  if (mappedAndroidKey) {
    ev.preventDefault();
    if (ev.repeat && ev.key.startsWith('F')) return;
    sendToPeer({ type: 'key', action: 'press', code: ev.code, key: mappedAndroidKey });
    return;
  }

  if (ev.key.length === 1 && !ev.ctrlKey && !ev.altKey && !ev.metaKey) {
    ev.preventDefault();
    sendToPeer({ type: 'text', text: ev.key });
  }
}

export function handleAndroidKeyboardUp(
  ev: React.KeyboardEvent<HTMLElement>,
  sendToPeer: (msg: Record<string, unknown>) => void,
  holdTimers: Map<string, HoldTimerEntry>
): void {
  if (ev.key === 'PageUp' || ev.key === 'PageDown') {
    const entry = holdTimers.get(ev.key);
    if (entry) {
      window.clearTimeout(entry.timer);
      if (entry.repeater) window.clearInterval(entry.repeater);
      holdTimers.delete(ev.key);
      if (!entry.held) {
        sendToPeer({
          type: 'key',
          action: 'press',
          code: ev.key,
          key: ev.key === 'PageUp' ? 'MediaPrevious' : 'MediaNext',
        });
      }
    }
  }
}
