package com.duo.remote.control

/**
 * Disabled-by-default AccessibilityService recovery slots used ONLY on Android 9 (API 28)
 * when AOSP's AccessibilityManagerService permanently deadlocks the primary
 * `DuoAccessibilityService` component in `CR FGSA DEAD` / `mBindingServices` after an APK update.
 *
 * On Android 10+ and healthy Android 9 devices, both services remain `android:enabled="false"`
 * and completely invisible in Android Settings.
 */
class DuoAccessibilityRecoveryService : DuoAccessibilityService()

class DuoAccessibilityStandbyService : DuoAccessibilityService()
