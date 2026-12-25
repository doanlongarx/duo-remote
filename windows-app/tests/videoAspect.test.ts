import test from 'node:test';
import assert from 'node:assert/strict';
import { align16, fitAspectAligned16 } from '../src/codecs/h264Utils';

test('fitAspectAligned16 preserves aspect ratio (<3% error) & 16px alignment across all 16 real-world screen ratios', () => {
  const devices: Array<[string, number, number]> = [
    ['MiBox 16:9', 1920, 1080],
    ['HTC 5G Hub 16:9', 2560, 1440],
    ['MiPad 5 Portrait 10:16', 1600, 2560],
    ['MiPad 5 Landscape 16:10', 2560, 1600],
    ['Huawei P60 Pro Portrait 9:20', 1220, 2700],
    ['Huawei P60 Pro Landscape 20:9', 2700, 1220],
    ['Phone 20:9', 1080, 2400],
    ['Phone 19.5:9', 1080, 2340],
    ['Laptop 1366x768', 1366, 768],
    ['Tablet 4:3', 2048, 1536],
    ['Tablet 3:4', 1536, 2048],
    ['Foldable Inner 5:6', 1812, 2176],
    ['Square 1:1', 1080, 1080],
    ['Ultrawide 21:9', 2560, 1080],
    ['Super Ultrawide 32:9', 3840, 1080],
    ['4K UHD 16:9', 3840, 2160],
  ];
  const caps = [854, 1280, 1600, 1920, 2560, 3840];

  for (const [label, srcW, srcH] of devices) {
    const srcAspect = srcW / srcH;
    for (const cap of caps) {
      const { width, height } = fitAspectAligned16(srcW, srcH, cap);
      assert.equal(width % 16, 0, `${label} cap=${cap} width=${width} must be %16`);
      assert.equal(height % 16, 0, `${label} cap=${cap} height=${height} must be %16`);
      assert.equal(width >= height, srcW >= srcH, `${label} cap=${cap} orientation flipped`);
      const outAspect = width / height;
      const relErr = Math.abs(outAspect - srcAspect) / srcAspect;
      assert.ok(relErr < 0.03, `${label} cap=${cap}: ${srcW}x${srcH} -> ${width}x${height} err=${(relErr * 100).toFixed(2)}%`);
    }
  }
});

test('align16 rounds to nearest macroblock so 1600x896 -> 1280x720 cleanly', () => {
  assert.equal(align16(717, 240, 3840), 720);
  const res = fitAspectAligned16(1600, 896, 1280);
  assert.deepEqual(res, { width: 1280, height: 720 });
});
