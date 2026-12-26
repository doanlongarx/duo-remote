/*
 * Android FreeRDP 3.34.x JNI Bridge for DUO Remote.
 * Based on FreeRDP/FreeRDP client/Android LibFreeRDP.java (MPL-2.0 / Apache-2.0).
 * Keeps exact JNI method & callback signatures required by libfreerdp-android.so.
 */
package com.freerdp.freerdpcore.services;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import androidx.collection.LongSparseArray;

import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LibFreeRDP {
    private static final String TAG = "DUO-LibFreeRDP";

    private static volatile EventListener listener;
    private static final ConcurrentHashMap<Long, UIEventListener> uiListeners = new ConcurrentHashMap<>();
    private static final LongSparseArray<Boolean> mInstanceState = new LongSparseArray<>();

    private static boolean mNativeLoaded = false;
    private static String mNativeLoadError = null;
    private static boolean mHasH264 = false;
    private static boolean mHasCameraRedirection = false;

    // FREERDP_CLIENT_KBD_MOD in freerdp/client.h
    public static final int KBD_MOD_LSHIFT = 0x01;
    public static final int KBD_MOD_RSHIFT = 0x02;
    public static final int KBD_MOD_LMENU = 0x04;
    public static final int KBD_MOD_RMENU = 0x08;
    public static final int KBD_MOD_LCONTROL = 0x10;
    public static final int KBD_MOD_RCONTROL = 0x20;
    public static final int KBD_MOD_LWIN = 0x40;
    public static final int KBD_MOD_RWIN = 0x80;

    // Pointer flags (MS-RDPBCGR TS_POINTER_EVENT)
    public static final int PTRFLAGS_LBUTTON = 0x1000;
    public static final int PTRFLAGS_RBUTTON = 0x2000;
    public static final int PTRFLAGS_MBUTTON = 0x4000;
    public static final int PTRFLAGS_DOWN = 0x8000;
    public static final int PTRFLAGS_MOVE = 0x0800;
    public static final int PTRFLAGS_WHEEL = 0x0200;
    public static final int PTRFLAGS_WHEEL_NEGATIVE = 0x0100;
    public static final int PTRFLAGS_HWHEEL = 0x0400;
    public static final int WHEEL_DELTA = 0x0078;

    static {
        try {
            System.loadLibrary("freerdp-android");
            String version = freerdp_get_jni_version();
            String[] versions = version.split("[\\.-]");
            if (versions.length > 0) {
                System.loadLibrary("freerdp-client" + versions[0]);
                System.loadLibrary("freerdp" + versions[0]);
                System.loadLibrary("winpr" + versions[0]);
            }
            Pattern pattern = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+).*");
            Matcher matcher = pattern.matcher(version);
            if (matcher.matches() && matcher.groupCount() >= 3) {
                int major = Integer.parseInt(matcher.group(1));
                int minor = Integer.parseInt(matcher.group(2));
                int patch = Integer.parseInt(matcher.group(3));
                if (major > 2 || minor > 5 || (minor == 5 && patch >= 1)) {
                    mHasH264 = freerdp_has_h264();
                }
            }
            mHasCameraRedirection = freerdp_has_camera_redirection();
            mNativeLoaded = true;
            Log.i(TAG, "Loaded FreeRDP " + version + " (H264=" + mHasH264 + ")");
        } catch (Throwable e) {
            mNativeLoaded = false;
            mNativeLoadError = e.getMessage();
            Log.e(TAG, "Failed to load FreeRDP native libraries: " + e);
        }
    }

    public static boolean isNativeAvailable() {
        return mNativeLoaded;
    }

    public static String getNativeLoadError() {
        return mNativeLoadError;
    }

    public static boolean hasH264Support() {
        return mNativeLoaded && mHasH264;
    }

    public static boolean hasCameraRedirectionSupport() {
        return mNativeLoaded && mHasCameraRedirection;
    }

    // ===== Native JNI Declarations (exact symbols in libfreerdp-android.so) =====
    private static native boolean freerdp_has_h264();
    private static native boolean freerdp_has_camera_redirection();
    private static native String freerdp_get_jni_version();
    private static native String freerdp_get_version();
    private static native String freerdp_get_build_revision();
    private static native String freerdp_get_build_config();
    private static native long freerdp_new(Context context);
    private static native void freerdp_free(long inst);
    private static native boolean freerdp_parse_arguments(long inst, String[] args);
    private static native boolean freerdp_connect(long inst);
    private static native boolean freerdp_disconnect(long inst);
    private static native void freerdp_set_foreground(long inst, boolean foreground);
    private static native boolean freerdp_update_graphics(long inst, Bitmap bitmap, int x, int y, int width, int height);
    private static native boolean freerdp_send_cursor_event(long inst, int x, int y, int flags);
    private static native boolean freerdp_send_key_event(long inst, int keycode, boolean down);
    private static native boolean freerdp_send_unicodekey_event(long inst, int keycode, boolean down);
    private static native boolean freerdp_send_key_as_unicode_event(long inst, int keycode, String text, int modmask, boolean down);
    private static native boolean freerdp_is_unicode_input_supported(long inst);
    private static native boolean freerdp_send_clipboard_data(long inst, String data);
    private static native boolean freerdp_send_clipboard_image_data(long inst, byte[] data, String mimeType);
    private static native boolean freerdp_send_monitor_layout(long inst, int width, int height);
    private static native String freerdp_get_last_error_string(long inst);

    // ===== Public Wrapper API =====
    public static void setEventListener(EventListener l) {
        listener = l;
    }

    public static void setUIEventListener(long inst, UIEventListener l) {
        if (l == null) uiListeners.remove(inst);
        else uiListeners.put(inst, l);
    }

    public static long newInstance(Context context) {
        return freerdp_new(context);
    }

    public static void freeInstance(long inst) {
        if (inst == 0L) return;
        uiListeners.remove(inst);
        synchronized (mInstanceState) {
            if (Boolean.TRUE.equals(mInstanceState.get(inst, false))) {
                freerdp_disconnect(inst);
            }
            long deadline = System.currentTimeMillis() + 3000L;
            while (Boolean.TRUE.equals(mInstanceState.get(inst, false)) && System.currentTimeMillis() < deadline) {
                try {
                    mInstanceState.wait(250L);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
            mInstanceState.remove(inst);
        }
        freerdp_free(inst);
    }

    public static boolean parseArguments(long inst, String[] args) {
        return freerdp_parse_arguments(inst, args);
    }

    public static boolean connect(long inst) {
        return freerdp_connect(inst);
    }

    public static boolean disconnect(long inst) {
        if (inst == 0L) return true;
        return freerdp_disconnect(inst);
    }

    public static void setForeground(long inst, boolean foreground) {
        if (inst != 0L) freerdp_set_foreground(inst, foreground);
    }

    public static boolean updateGraphics(long inst, Bitmap bitmap, int x, int y, int width, int height) {
        return freerdp_update_graphics(inst, bitmap, x, y, width, height);
    }

    public static boolean sendCursorEvent(long inst, int x, int y, int flags) {
        return freerdp_send_cursor_event(inst, x, y, flags);
    }

    public static boolean sendKeyEvent(long inst, int keycode, boolean down) {
        return freerdp_send_key_event(inst, keycode, down);
    }

    public static boolean sendUnicodeKeyEvent(long inst, int keycode, boolean down) {
        return freerdp_send_unicodekey_event(inst, keycode, down);
    }

    public static boolean sendKeyAsUnicodeEvent(long inst, int keycode, int unicode, int modmask, boolean down) {
        String text = "";
        if (unicode > 0 && Character.isValidCodePoint(unicode) && Character.getType(unicode) != Character.SURROGATE) {
            text = new String(Character.toChars(unicode));
        }
        return freerdp_send_key_as_unicode_event(inst, keycode, text, modmask, down);
    }

    public static boolean isUnicodeInputSupported(long inst) {
        return freerdp_is_unicode_input_supported(inst);
    }

    public static boolean sendClipboardData(long inst, String data) {
        return freerdp_send_clipboard_data(inst, data);
    }

    public static boolean sendMonitorLayout(long inst, int width, int height) {
        return freerdp_send_monitor_layout(inst, width, height);
    }

    public static String getLastErrorString(long inst) {
        if (!mNativeLoaded || inst == 0L) return "";
        try {
            String s = freerdp_get_last_error_string(inst);
            return s != null ? s : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String getVersion() {
        return mNativeLoaded ? freerdp_get_version() : "unavailable";
    }

    // ===== Static JNI Callbacks invoked by libfreerdp-android.so =====
    private static void OnConnectionSuccess(long inst) {
        synchronized (mInstanceState) {
            mInstanceState.append(inst, true);
            mInstanceState.notifyAll();
        }
        EventListener l = listener;
        if (l != null) l.OnConnectionSuccess(inst);
    }

    private static void OnConnectionFailure(long inst) {
        synchronized (mInstanceState) {
            mInstanceState.remove(inst);
            mInstanceState.notifyAll();
        }
        EventListener l = listener;
        if (l != null) l.OnConnectionFailure(inst);
    }

    private static void OnPreConnect(long inst) {
        EventListener l = listener;
        if (l != null) l.OnPreConnect(inst);
    }

    private static void OnDisconnecting(long inst) {
        EventListener l = listener;
        if (l != null) l.OnDisconnecting(inst);
    }

    private static void OnDisconnected(long inst) {
        synchronized (mInstanceState) {
            mInstanceState.remove(inst);
            mInstanceState.notifyAll();
        }
        EventListener l = listener;
        if (l != null) l.OnDisconnected(inst);
    }

    private static void OnSettingsChanged(long inst, int width, int height, int bpp) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnSettingsChanged(width, height, bpp);
    }

    private static boolean OnAuthenticate(long inst, StringBuilder username, StringBuilder domain, StringBuilder password) {
        UIEventListener ui = uiListeners.get(inst);
        return ui != null && ui.OnAuthenticate(username, domain, password);
    }

    private static boolean OnGatewayAuthenticate(long inst, StringBuilder username, StringBuilder domain, StringBuilder password) {
        UIEventListener ui = uiListeners.get(inst);
        return ui != null && ui.OnGatewayAuthenticate(username, domain, password);
    }

    private static int OnVerifyCertificateEx(long inst, String host, long port, String commonName,
                                             String subject, String issuer, String fingerprint, long flags) {
        UIEventListener ui = uiListeners.get(inst);
        return ui != null ? ui.OnVerifiyCertificateEx(host, port, commonName, subject, issuer, fingerprint, flags) : 1;
    }

    private static int OnVerifyChangedCertificateEx(long inst, String host, long port, String commonName,
                                                    String subject, String issuer, String fingerprint,
                                                    String oldSubject, String oldIssuer, String oldFingerprint, long flags) {
        UIEventListener ui = uiListeners.get(inst);
        return ui != null ? ui.OnVerifyChangedCertificateEx(host, port, commonName, subject, issuer, fingerprint, oldSubject, oldIssuer, oldFingerprint, flags) : 1;
    }

    private static boolean OnExperimentalFeature(long inst, int feature) {
        UIEventListener ui = uiListeners.get(inst);
        return ui == null || ui.OnExperimentalFeature(feature);
    }

    private static void OnGraphicsUpdate(long inst, int x, int y, int width, int height) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnGraphicsUpdate(x, y, width, height);
    }

    private static void OnGraphicsResize(long inst, int width, int height, int bpp) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnGraphicsResize(width, height, bpp);
    }

    private static void OnRemoteClipboardChanged(long inst, String data) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRemoteClipboardChanged(data);
    }

    private static void OnRemoteClipboardImageChanged(long inst, byte[] data) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRemoteClipboardImageChanged(data);
    }

    private static void OnPointerSet(long inst, int[] pixels, int width, int height, int hotX, int hotY) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnPointerSet(pixels, width, height, hotX, hotY);
    }

    private static void OnPointerSetNull(long inst) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnPointerSetNull();
    }

    private static void OnReconnecting(long inst) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnReconnecting();
    }

    private static void OnPointerSetDefault(long inst) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnPointerSetDefault();
    }

    private static void OnRailWindowUpdate(long inst, long windowId, int width, int height, int[] pixels) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRailWindowUpdate(windowId, width, height, pixels);
    }

    private static void OnRailWindowMove(long inst, long windowId, int x, int y, int w, int h) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRailWindowMove(windowId, x, y, w, h);
    }

    private static void OnRailWindowHide(long inst, long windowId) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRailWindowHide(windowId);
    }

    private static void OnRailWindowDestroy(long inst, long windowId) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRailWindowDestroy(windowId);
    }

    private static void OnRailSessionEnd(long inst) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRailSessionEnd();
    }

    private static void OnRailMonitoredDesktop(long inst, long[] windowIds, long activeWindowId) {
        UIEventListener ui = uiListeners.get(inst);
        if (ui != null) ui.OnRailMonitoredDesktop(windowIds, activeWindowId);
    }

    public interface EventListener {
        void OnPreConnect(long instance);
        void OnConnectionSuccess(long instance);
        void OnConnectionFailure(long instance);
        void OnDisconnecting(long instance);
        void OnDisconnected(long instance);
    }

    public interface UIEventListener {
        void OnSettingsChanged(int width, int height, int bpp);
        void OnReconnecting();
        boolean OnAuthenticate(StringBuilder username, StringBuilder domain, StringBuilder password);
        boolean OnGatewayAuthenticate(StringBuilder username, StringBuilder domain, StringBuilder password);
        int OnVerifiyCertificateEx(String host, long port, String commonName, String subject, String issuer, String fingerprint, long flags);
        int OnVerifyChangedCertificateEx(String host, long port, String commonName, String subject, String issuer, String fingerprint, String oldSubject, String oldIssuer, String oldFingerprint, long flags);
        boolean OnExperimentalFeature(int feature);
        void OnGraphicsUpdate(int x, int y, int width, int height);
        void OnGraphicsResize(int width, int height, int bpp);
        void OnRemoteClipboardChanged(String data);
        void OnRemoteClipboardImageChanged(byte[] data);
        void OnPointerSet(int[] pixels, int width, int height, int hotX, int hotY);
        void OnPointerSetNull();
        void OnPointerSetDefault();
        void OnRailWindowUpdate(long windowId, int width, int height, int[] pixels);
        void OnRailWindowMove(long windowId, int x, int y, int w, int h);
        void OnRailWindowHide(long windowId);
        void OnRailWindowDestroy(long windowId);
        void OnRailSessionEnd();
        void OnRailMonitoredDesktop(long[] windowIds, long activeWindowId);
    }
}
