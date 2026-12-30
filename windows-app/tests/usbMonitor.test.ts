import test from 'node:test';
import assert from 'node:assert/strict';
import { UsbHotplugMonitor } from '../electron/usbMonitor';

test('UsbHotplugMonitor: suppressAutoConnect blocks auto-reconnect until cleared', () => {
  const monitor = new UsbHotplugMonitor({
    hasUsbPeerConnected: () => false,
    isHostLocked: () => true,
    onEvent: () => {},
  });

  const serial = 'SWE0223427006901';
  assert.equal(monitor.isAutoConnectSuppressed(serial), false);
  assert.deepEqual(monitor.getSuppressedSerials(), []);

  monitor.suppressAutoConnect(serial);
  assert.equal(monitor.isAutoConnectSuppressed(serial), true);
  assert.deepEqual(monitor.getSuppressedSerials(), [serial]);

  // Clearing a different serial leaves the suppressed serial untouched
  monitor.clearAutoConnectSuppression('OTHER_SERIAL');
  assert.equal(monitor.isAutoConnectSuppressed(serial), true);

  // Clearing the exact serial re-enables auto-connect
  monitor.clearAutoConnectSuppression(serial);
  assert.equal(monitor.isAutoConnectSuppressed(serial), false);
  assert.deepEqual(monitor.getSuppressedSerials(), []);
});

test('UsbHotplugMonitor: suppressAutoConnect() with no serial suppresses all known USB serials', () => {
  const monitor = new UsbHotplugMonitor({
    hasUsbPeerConnected: () => false,
    isHostLocked: () => true,
    onEvent: () => {},
  });

  monitor.markHandled('SWE0223427006901');
  monitor.markHandled('MIPAD5_USB_001');
  monitor.suppressAutoConnect();

  assert.equal(monitor.isAutoConnectSuppressed('SWE0223427006901'), true);
  assert.equal(monitor.isAutoConnectSuppressed('MIPAD5_USB_001'), true);

  monitor.clearAutoConnectSuppression();
  assert.deepEqual(monitor.getSuppressedSerials(), []);
});
