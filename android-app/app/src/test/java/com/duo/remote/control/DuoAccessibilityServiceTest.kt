package com.duo.remote.control

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuoAccessibilityServiceTest {

    @Test
    fun matchesFullComponentNameInMultiServiceSetting() {
        val raw =
            "com.tieume.launchpadtv/com.tieume.launchpadtv.voice.VoiceKeyService:" +
                "com.xda.nobar/com.xda.nobar.services.Actions:" +
                "com.duo.remote/com.duo.remote.control.DuoAccessibilityService"
        assertTrue(DuoAccessibilityService.isComponentListedInEnabledServices(raw, "com.duo.remote"))
    }

    @Test
    fun matchesShortComponentNameWithWhitespace() {
        val raw = " com.tieume.launchpadtv/.voice.VoiceKeyService : com.duo.remote/.control.DuoAccessibilityService "
        assertTrue(DuoAccessibilityService.isComponentListedInEnabledServices(raw, "com.duo.remote"))
    }

    @Test
    fun matchesAndroid9RecoveryAndStandbySlots() {
        val rec = "com.xda.nobar/.services.Actions:com.duo.remote/com.duo.remote.control.DuoAccessibilityRecoveryService"
        val standby = "com.duo.remote/.control.DuoAccessibilityStandbyService"
        assertTrue(DuoAccessibilityService.isComponentListedInEnabledServices(rec, "com.duo.remote"))
        assertTrue(DuoAccessibilityService.isComponentListedInEnabledServices(standby, "com.duo.remote"))
    }

    @Test
    fun rejectsUnrelatedPackagesAndBlankValues() {
        assertFalse(DuoAccessibilityService.isComponentListedInEnabledServices(null, "com.duo.remote"))
        assertFalse(DuoAccessibilityService.isComponentListedInEnabledServices("", "com.duo.remote"))
        assertFalse(
            DuoAccessibilityService.isComponentListedInEnabledServices(
                "com.tieume.launchpadtv/.voice.VoiceKeyService:com.xda.nobar/.services.Actions",
                "com.duo.remote"
            )
        )
        assertFalse(
            DuoAccessibilityService.isComponentListedInEnabledServices(
                "com.other.app/com.duo.remote.control.DuoAccessibilityService",
                "com.duo.remote"
            )
        )
    }
}
