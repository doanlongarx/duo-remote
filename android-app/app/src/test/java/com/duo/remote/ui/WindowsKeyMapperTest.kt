package com.duo.remote.ui

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsKeyMapperTest {

    @Test
    fun `maps core letters, digits, F1-F12, modifiers and OEM symbols to Windows VK`() {
        assertEquals(0x41, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_A)?.vk)
        assertEquals(0x5A, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_Z)?.vk)
        assertEquals(0x30, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_0)?.vk)
        assertEquals(0x70, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_F1)?.vk)
        assertEquals(0x7B, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_F12)?.vk)
        assertEquals(0xA2, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_CTRL_LEFT)?.vk)
        assertTrue(WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_CTRL_LEFT)?.isModifier == true)
        assertEquals(0x5B, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_META_LEFT)?.vk)
        assertEquals(0xBF, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_SLASH)?.vk)
        assertEquals(0xC0, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_GRAVE)?.vk)
        assertEquals(0x2E, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_FORWARD_DEL)?.vk)
        assertEquals(0x2C, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_SYSRQ)?.vk)
    }

    @Test
    fun `maps touch characters to Windows VK for sticky modifier shortcuts`() {
        val s = WindowsKeyMapper.mapCharToWindowsKey('s')
        assertNotNull(s)
        assertEquals(0x53, s!!.first.vk)
        assertFalse(s.second)

        val slash = WindowsKeyMapper.mapCharToWindowsKey('/')
        assertNotNull(slash)
        assertEquals(0xBF, slash!!.first.vk)
        assertFalse(slash.second)

        val upperP = WindowsKeyMapper.mapCharToWindowsKey('P')
        assertNotNull(upperP)
        assertEquals(0x50, upperP!!.first.vk)
        assertTrue(upperP.second)
    }

    @Test
    fun `viewport lift returns zero when Windows input line is already visible above keyboard`() {
        val shift = WindowsKeyMapper.computeImeViewportShiftPx(
            viewportHeightPx = 1080f,
            contentTopPx = 0f,
            contentHeightPx = 1080f,
            imeBottomPx = 540f,
            accessoryBarPx = 88f,
            clearanceMarginPx = 36f,
            focusTopNorm = 0.20f,
            focusBottomNorm = 0.26f
        )
        assertEquals(0f, shift, 0.01f)
    }

    @Test
    fun `viewport lift shifts up by exact pixels needed to reveal bottom Windows input line`() {
        // Screen 1080px, keyboard 540px + accessory 88px + margin 36px => visible safe bottom = 416px
        // Input box bottom at 0.85 * 1080 = 918px => needed shift = 918 - 416 = 502px
        val shift = WindowsKeyMapper.computeImeViewportShiftPx(
            viewportHeightPx = 1080f,
            contentTopPx = 0f,
            contentHeightPx = 1080f,
            imeBottomPx = 540f,
            accessoryBarPx = 88f,
            clearanceMarginPx = 36f,
            focusTopNorm = 0.80f,
            focusBottomNorm = 0.85f
        )
        assertEquals(502f, shift, 0.5f)
    }

    @Test
    fun `viewport lift uses tapped Y fallback when giant editor rect covers whole window`() {
        val shift = WindowsKeyMapper.computeImeViewportShiftPx(
            viewportHeightPx = 1080f,
            contentTopPx = 0f,
            contentHeightPx = 1080f,
            imeBottomPx = 500f,
            accessoryBarPx = 80f,
            clearanceMarginPx = 20f,
            focusTopNorm = 0.05f,
            focusBottomNorm = 0.95f, // giant editor container (height = 0.90 > 0.28)
            fallbackTapNormY = 0.70f // user tapped at 70% down -> targetBottom = 0.745 * 1080 = 804.6
        )
        // safe bottom = 1080 - 500 - 80 - 20 = 480 => shift = 804.6 - 480 = 324.6
        assertEquals(324.6f, shift, 1.0f)
    }

    @Test
    fun `sticky modifier toggles one-shot and locked modes cleanly`() {
        var mods = StickyWinMods()
        mods = mods.toggleCtrl(lock = false)
        assertEquals(1, mods.ctrl)
        assertTrue(mods.hasCommandMod)
        mods = mods.consumeOneShots()
        assertEquals(0, mods.ctrl)
        assertFalse(mods.hasCommandMod)

        mods = mods.toggleShift(lock = true)
        assertEquals(2, mods.shift)
        mods = mods.consumeOneShots()
        assertEquals(2, mods.shift) // locked stays active
        mods = mods.toggleShift(lock = false)
        assertEquals(0, mods.shift)
    }

    @Test
    fun `RDP pointer classifier recognizes Windows I-Beam and rejects Arrow and Vertical Resize`() {
        val opaque = 0xFF000000.toInt()
        fun makeBitmap(w: Int = 32, h: Int = 32, draw: (IntArray) -> Unit): IntArray {
            val px = IntArray(w * h)
            draw(px)
            return px
        }

        // 1. Standard 32x32 Windows I-Beam (9px serifs at top/bottom, 1px vertical stem, centered hotspot)
        val ibeam = makeBitmap { px ->
            for (x in 11..19) {
                px[6 * 32 + x] = opaque
                px[7 * 32 + x] = opaque
                px[24 * 32 + x] = opaque
                px[25 * 32 + x] = opaque
            }
            for (y in 8..23) {
                px[y * 32 + 15] = opaque
            }
        }
        assertTrue(com.duo.remote.network.DuoEmbeddedRdpSession.classifyPointerIsIBeam(ibeam, 32, 32, 15, 16))

        // 2. Standard Arrow (hotspot at top-left 0,0)
        val arrow = makeBitmap { px ->
            for (y in 0..18) {
                val maxX = if (y <= 12) y else 5
                for (x in 0..maxX) px[y * 32 + x] = opaque
            }
        }
        assertFalse(com.duo.remote.network.DuoEmbeddedRdpSession.classifyPointerIsIBeam(arrow, 32, 32, 0, 0))

        // 3. Vertical Resize double-arrow IDC_SIZENS (pointed 1px tips at top/bottom, wide arrowheads inside)
        val resizeNs = makeBitmap { px ->
            for (i in 0..4) {
                for (x in (15 - i)..(15 + i)) {
                    px[(5 + i) * 32 + x] = opaque
                    px[(25 - i) * 32 + x] = opaque
                }
            }
            for (y in 10..20) px[y * 32 + 15] = opaque
        }
        assertFalse(com.duo.remote.network.DuoEmbeddedRdpSession.classifyPointerIsIBeam(resizeNs, 32, 32, 15, 15))
    }

    @Test
    fun `Windows Virtual Keyboard layout matches standard 5-row Windows Touch Keyboard with valid VK codes`() {
        val rows = WindowsVirtualKeyboardLayout.allRows
        assertEquals(5, rows.size)
        assertEquals(15, rows[0].size) // Esc, `, 1..0, -, =, Backspace
        assertEquals(15, rows[1].size) // Tab, q..p, [, ], \, Del
        assertEquals(13, rows[2].size) // Caps, a..l, ;, ', Enter
        assertEquals(13, rows[3].size) // Shift, z..m, ,, ., /, Up, Shift
        assertEquals(12, rows[4].size) // Fn, Emoji, Ctrl, Win, Alt, Space, Alt, Ctrl, Left, Down, Right, ENG

        val allKeys = rows.flatten()
        val ids = allKeys.map { it.id }.toSet()
        assertEquals(allKeys.size, ids.size) // all key IDs unique

        // Verify all 26 letters and all F1..F12 Fn mappings exist with true Windows VK codes
        val letters = allKeys.filter { it.kind == WinVKeyKind.LETTER }
        assertEquals(26, letters.size)
        assertEquals(0x41, letters.first { it.id == "a" }.vk)
        assertEquals(0x5A, letters.first { it.id == "z" }.vk)

        val fnKeys = rows[0].filter { it.fnLabel.startsWith("F") }
        assertEquals(12, fnKeys.size)
        assertEquals(0x70, fnKeys.first { it.fnLabel == "F1" }.fnVk)
        assertEquals(0x7B, fnKeys.first { it.fnLabel == "F12" }.fnVk)

        // Verify critical Windows keys
        assertEquals(0x1B, allKeys.first { it.id == "esc" }.vk)
        assertEquals(0x08, allKeys.first { it.id == "backspace" }.vk)
        assertEquals(0x2E, allKeys.first { it.id == "del" }.vk)
        assertEquals(0x2D, allKeys.first { it.id == "del" }.fnVk)
        assertEquals(0x14, allKeys.first { it.id == "caps" }.vk)
        assertEquals(0x0D, allKeys.first { it.id == "enter" }.vk)
        assertEquals(0x5B, allKeys.first { it.id == "win" }.vk)
        assertEquals(0x24, allKeys.first { it.id == "left" }.fnVk)  // Home
        assertEquals(0x23, allKeys.first { it.id == "right" }.fnVk) // End
        assertEquals(0x21, allKeys.first { it.id == "up" }.fnVk)    // PgUp
        assertEquals(0x22, allKeys.first { it.id == "down" }.fnVk)  // PgDn
    }

    @Test
    fun `voice input helper resolves locales, formats Vietnamese text and prioritizes Google STT`() {
        assertEquals("vi-VN", DuoVoiceInputHelper.resolveDefaultVoiceLocale("vi"))
        assertEquals("en-US", DuoVoiceInputHelper.resolveDefaultVoiceLocale("en"))
        assertEquals("vi-VN", DuoVoiceInputHelper.resolveDefaultVoiceLocale("auto", java.util.Locale("vi", "VN")))
        assertEquals("en-US", DuoVoiceInputHelper.resolveDefaultVoiceLocale("auto", java.util.Locale.US))
        assertEquals("en-US", DuoVoiceInputHelper.toggleVoiceLocale("vi-VN"))
        assertEquals("vi-VN", DuoVoiceInputHelper.toggleVoiceLocale("en-US"))
        assertEquals("VI", DuoVoiceInputHelper.shortLocaleLabel("vi-VN"))
        assertEquals("EN", DuoVoiceInputHelper.shortLocaleLabel("en-US"))

        // Vietnamese diacritics + whitespace cleanup + consecutive dictation spacing
        assertEquals(
            "Xin chào mọi người",
            DuoVoiceInputHelper.formatRecognizedText("  Xin   chào\nmọi người  ", prependSpace = false)
        )
        assertEquals(
            " tiếp tục câu",
            DuoVoiceInputHelper.formatRecognizedText("tiếp tục câu", prependSpace = true)
        )
        assertEquals(
            ", cảm ơn",
            DuoVoiceInputHelper.formatRecognizedText(", cảm ơn", prependSpace = true)
        )
        assertEquals("", DuoVoiceInputHelper.formatRecognizedText("   \n  ", prependSpace = true))

        // RecognitionService ordering puts Google Speech Services ahead of vendor-only stubs
        val ordered = DuoVoiceInputHelper.orderRecognitionServices(
            listOf(
                "com.huawei.vassistant" to "com.huawei.vassistant.SpeechSvc",
                "com.samsung.android.bixby.agent" to "com.samsung.Svc",
                "com.google.android.tts" to "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService",
                "com.google.android.googlequicksearchbox" to "com.google.android.voicesearch.serviceapi.GoogleRecognitionService"
            )
        )
        assertEquals("com.google.android.tts", ordered[0].first)
        assertEquals("com.google.android.googlequicksearchbox", ordered[1].first)
        assertEquals("com.samsung.android.bixby.agent", ordered[2].first)
        assertEquals("com.huawei.vassistant", ordered[3].first)

        // Failover classification: service/client/busy/network errors fail over; no-match/timeout/audio do not
        assertTrue(DuoVoiceInputHelper.shouldFailoverEngine(android.speech.SpeechRecognizer.ERROR_CLIENT, true))
        assertTrue(DuoVoiceInputHelper.shouldFailoverEngine(android.speech.SpeechRecognizer.ERROR_SERVER, true))
        assertTrue(DuoVoiceInputHelper.shouldFailoverEngine(android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, true))
        assertFalse(DuoVoiceInputHelper.shouldFailoverEngine(android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, false))
        assertFalse(DuoVoiceInputHelper.shouldFailoverEngine(android.speech.SpeechRecognizer.ERROR_NO_MATCH, true))
        assertFalse(DuoVoiceInputHelper.shouldFailoverEngine(android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT, true))
        assertFalse(DuoVoiceInputHelper.shouldFailoverEngine(android.speech.SpeechRecognizer.ERROR_AUDIO, true))
        assertTrue(DuoVoiceInputHelper.mapSpeechErrorToVietnamese(android.speech.SpeechRecognizer.ERROR_NO_MATCH).isNotBlank())
    }

    @Test
    fun `RDP selection gesture helper resolves genuine double-click, drag thresholds and clamped floating bar`() {
        // After long-press drag starts earlier than immediate drag so short words select cleanly
        assertTrue(RdpSelectionGestureHelper.dragThresholdPx(afterLongPress = true, density = 3f) <
            RdpSelectionGestureHelper.dragThresholdPx(afterLongPress = false, density = 3f))
        assertTrue(RdpSelectionGestureHelper.shouldStartDrag(14f, afterLongPress = true, density = 3f))
        assertFalse(RdpSelectionGestureHelper.shouldStartDrag(6f, afterLongPress = false, density = 3f))
        assertTrue(RdpSelectionGestureHelper.isTapAndDragWindow(320L))
        assertFalse(RdpSelectionGestureHelper.isTapAndDragWindow(500L))

        // Consecutive taps near same spot lock onto tap #1's exact remote pixel for true Windows Double/Triple-Click
        val tap1 = RdpSelectionGestureHelper.resolveMultiTap(
            tapViewX = 400f, tapViewY = 300f, remoteX = 800, remoteY = 500,
            nowMs = 1000L, lastTapMs = 0L, lastTapViewX = 0f, lastTapViewY = 0f,
            lastTapRemoteX = -1, lastTapRemoteY = -1, prevTapCount = 0, density = 3f
        )
        assertEquals(1, tap1.tapCount)
        assertEquals(800, tap1.clickX)
        assertFalse(tap1.isWordOrLineSelection)

        val tap2 = RdpSelectionGestureHelper.resolveMultiTap(
            tapViewX = 414f, tapViewY = 308f, remoteX = 825, remoteY = 515,
            nowMs = 1220L, lastTapMs = 1000L, lastTapViewX = 400f, lastTapViewY = 300f,
            lastTapRemoteX = 800, lastTapRemoteY = 500, prevTapCount = 1, density = 3f
        )
        assertEquals(2, tap2.tapCount)
        assertEquals(800, tap2.clickX) // locked to exact anchor pixel so Windows SM_CXDOUBLECLK succeeds!
        assertEquals(500, tap2.clickY)
        assertTrue(tap2.isWordOrLineSelection)

        val tap3 = RdpSelectionGestureHelper.resolveMultiTap(
            tapViewX = 406f, tapViewY = 304f, remoteX = 812, remoteY = 508,
            nowMs = 1450L, lastTapMs = 1220L, lastTapViewX = 414f, lastTapViewY = 308f,
            lastTapRemoteX = 800, lastTapRemoteY = 500, prevTapCount = 2, density = 3f
        )
        assertEquals(3, tap3.tapCount)
        assertEquals(800, tap3.clickX)
        assertTrue(tap3.isWordOrLineSelection)

        // Floating Copy/Cut/Paste bar clamps inside screen bounds even near top-left edge
        val (bx, by) = RdpSelectionGestureHelper.computeFloatingBarOffsetPx(
            anchorScreenX = 20f, anchorScreenY = 30f,
            viewportW = 2400f, viewportH = 1080f,
            barWidthPx = 880f, barHeightPx = 114f, density = 3f
        )
        assertTrue(bx >= 36)
        assertTrue(by >= 100) // flips below selection when too close to top HUD

        // Android-style long-press word highlight activates over text contexts and skips desktop icons
        assertTrue(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = true, keyboardOpen = false, remoteInputActive = false))
        assertTrue(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = false, keyboardOpen = true, remoteInputActive = false))
        assertTrue(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = false, keyboardOpen = false, remoteInputActive = true))
        assertFalse(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = false, keyboardOpen = false, remoteInputActive = false))

        // Word handle placement separates left & right teardrop handles cleanly around word center
        val (leftH, rightH) = RdpSelectionGestureHelper.buildWordSelectionHandles(500f, 300f, 2400f, 3f)
        assertTrue(leftH.first < 500f && rightH.first > 500f)
        assertTrue(rightH.first - leftH.first >= 80f)

        // Reverse drag normalization always keeps start before end in reading order
        val reversed = RdpTextSelectionOverlayState(
            startViewX = 700f, startViewY = 300f, endViewX = 420f, endViewY = 305f,
            startRx = 1400, startRy = 600, endRx = 840, endRy = 610
        )
        val norm = RdpSelectionGestureHelper.normalizeSelectionOrder(reversed, lineTolerancePx = 66f)
        assertEquals(420f, norm.startViewX, 0.01f)
        assertEquals(700f, norm.endViewX, 0.01f)
        assertEquals(840, norm.startRx)
        assertEquals(1400, norm.endRx)
    }

    @Test
    fun `RDP auto sign-in normalizes multi-path credKeys, handles NLA fallback and detects auth failures`() {
        assertEquals("772332932", com.duo.remote.network.DuoEmbeddedRdpSession.canonicalCredKey("772-332-932"))
        assertEquals("772332932", com.duo.remote.network.DuoEmbeddedRdpSession.canonicalCredKey(" 772 332 932 "))
        assertEquals("administrator", com.duo.remote.network.DuoEmbeddedRdpSession.canonicalCredKey("Administrator"))

        // Multi-alias keys link deviceId, deviceName & LAN IP while skipping loopback 127.0.0.1
        val aliasesP2p = com.duo.remote.network.DuoEmbeddedRdpSession.buildCredAliasKeys(
            credKey = "772-332-932",
            deviceName = "Administrator",
            host = "127.0.0.1"
        )
        assertTrue("772332932" in aliasesP2p)
        assertTrue("772-332-932" in aliasesP2p)
        assertTrue("administrator" in aliasesP2p)
        assertFalse("127001" in aliasesP2p)

        val aliasesLan = com.duo.remote.network.DuoEmbeddedRdpSession.buildCredAliasKeys(
            credKey = "772-332-932",
            deviceName = "Administrator",
            host = "192.168.1.100"
        )
        assertTrue("1921681100" in aliasesLan)

        // Auto sign-in fills attempt 1 & attempt 2 (NLA->TLS fallback) cleanly, prompts on attempt 3+ or forcePrompt
        assertTrue(com.duo.remote.network.DuoEmbeddedRdpSession.shouldAutoFillRdpAuth(1, hasSavedCred = false, pendingUser = "ADMIN", pendingPass = "", forcePrompt = false))
        assertTrue(com.duo.remote.network.DuoEmbeddedRdpSession.shouldAutoFillRdpAuth(2, hasSavedCred = true, pendingUser = "ADMIN", pendingPass = "secret", forcePrompt = false))
        assertTrue(com.duo.remote.network.DuoEmbeddedRdpSession.shouldAutoFillRdpAuth(2, hasSavedCred = false, pendingUser = "ADMIN", pendingPass = "", forcePrompt = false))
        assertFalse(com.duo.remote.network.DuoEmbeddedRdpSession.shouldAutoFillRdpAuth(3, hasSavedCred = true, pendingUser = "ADMIN", pendingPass = "wrong", forcePrompt = false))
        assertFalse(com.duo.remote.network.DuoEmbeddedRdpSession.shouldAutoFillRdpAuth(1, hasSavedCred = true, pendingUser = "ADMIN", pendingPass = "secret", forcePrompt = true))

        // Auth failure classifier distinguishes bad password from transient network disconnects
        assertTrue(com.duo.remote.network.DuoEmbeddedRdpSession.isRdpAuthFailureError("ERRCONNECT_LOGON_FAILURE (0x00020014)"))
        assertTrue(com.duo.remote.network.DuoEmbeddedRdpSession.isRdpAuthFailureError("ERRCONNECT_AUTHENTICATION_FAILED"))
        assertFalse(com.duo.remote.network.DuoEmbeddedRdpSession.isRdpAuthFailureError("Connection timed out"))
    }

    @Test
    fun `compact keyboard default, right newline key, portrait auto-zoom, pinch zoom and Windows 11 touchpad gestures`() {
        // 1. Compact keyboard default + right Shift replaced with Newline (Shift+Enter)
        val defaults = WindowsTouchpadSettings()
        assertTrue(defaults.compactKeyboardDefault)
        assertTrue(defaults.portraitAutoZoomInput)
        assertTrue(defaults.autoTouchpadOnExternalDisplay)
        assertTrue(defaults.pinchToZoom)
        assertTrue(defaults.twoFingerScroll)
        val rightKeyRow4 = WindowsVirtualKeyboardLayout.row4.last()
        assertEquals("newline", rightKeyRow4.id)
        assertEquals(WinVKeyKind.NEWLINE, rightKeyRow4.kind)
        assertEquals(0x0D, rightKeyRow4.vk)
        assertEquals(0xB3, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)?.vk)
        assertEquals(0xAF, WindowsKeyMapper.mapAndroidKeyCode(KeyEvent.KEYCODE_VOLUME_UP)?.vk)

        // 2. Portrait auto-zoom fits Windows input box width to ~92% of portrait phone screen
        val portraitZoom = WindowsTouchpadEngine.computePortraitInputZoom(
            viewportW = 1220f,
            viewportH = 2700f,
            rdpW = 1600f,
            rdpH = 900f,
            keyboardHeightPx = 620f,
            rectLeft = 0.56f,
            rectTop = 0.80f,
            rectRight = 0.96f, // width = 0.40 -> 0.92 / 0.40 = 2.3x!
            rectBottom = 0.88f,
            fallbackTapNx = 0.76f,
            fallbackTapNy = 0.84f,
            density = 3f
        )
        assertEquals(2.3f, portraitZoom.zoom, 0.05f)
        assertTrue(portraitZoom.panX < 0f) // pans left to center right-side Antigravity input box!
        // Landscape stays 1.0x
        val landscapeZoom = WindowsTouchpadEngine.computePortraitInputZoom(
            viewportW = 2700f, viewportH = 1220f, rdpW = 1600f, rdpH = 900f,
            keyboardHeightPx = 500f, rectLeft = 0.56f, rectTop = 0.80f, rectRight = 0.96f, rectBottom = 0.88f,
            fallbackTapNx = 0.76f, fallbackTapNy = 0.84f, density = 3f
        )
        assertEquals(1f, landscapeZoom.zoom, 0.01f)

        // 3. 2-finger pinch zoom vs 2-finger parallel scroll disambiguation
        assertEquals(
            TwoFingerGestureMode.PINCH_ZOOM,
            WindowsTouchpadEngine.classifyTwoFingerGesture(spanDeltaPx = 95f, centroidMovePx = 12f, pinchEnabled = true, scrollEnabled = true, density = 3f)
        )
        assertEquals(
            TwoFingerGestureMode.PARALLEL_SCROLL,
            WindowsTouchpadEngine.classifyTwoFingerGesture(spanDeltaPx = 8f, centroidMovePx = 70f, pinchEnabled = true, scrollEnabled = true, density = 3f)
        )
        val zoomed = WindowsTouchpadEngine.computePinchZoomPan(
            oldZoom = 1f, oldPanX = 0f, oldPanY = 0f,
            spanRatio = 1.5f, focalX = 600f, focalY = 500f, dFocalX = 0f, dFocalY = 0f,
            viewportW = 1200f, viewportH = 1000f, baseDrawW = 1200f, baseDrawH = 675f
        )
        assertEquals(1.5f, zoomed.zoom, 0.01f)

        // Realistic 120Hz/240Hz micro-pinch steps (1.2% per frame) MUST accumulate smoothly from 1.0x without snapping back!
        var cur = PortraitZoomViewport(1f, 0f, 0f)
        repeat(60) {
            cur = WindowsTouchpadEngine.computePinchZoomPan(
                oldZoom = cur.zoom, oldPanX = cur.panX, oldPanY = cur.panY,
                spanRatio = 1.012f, focalX = 610f, focalY = 1350f, dFocalX = 0f, dFocalY = 0f,
                viewportW = 1220f, viewportH = 2700f, baseDrawW = 1220f, baseDrawH = 686f
            )
        }
        assertTrue("120Hz micro-pinch must accumulate past 2.0x (was ${cur.zoom})", cur.zoom > 2.0f)
        assertTrue(WindowsTouchpadEngine.shouldUpgradeScrollToPinch(spanDeltaPx = 90f, centroidMovePx = 60f, pinchEnabled = true, density = 3f))

        // 4. Scroll directions (down_scrolls_up vs down_scrolls_down)
        assertTrue(WindowsTouchpadEngine.computeWheelDeltaUnits(20f, "down_scrolls_up") > 0)
        assertTrue(WindowsTouchpadEngine.computeWheelDeltaUnits(20f, "down_scrolls_down") < 0)

        // 5. Lower-right corner right-click & external mouse touchpad suppression
        assertTrue(WindowsTouchpadEngine.isInLowerRightCorner(900f, 900f, 1000f, 1000f))
        assertFalse(WindowsTouchpadEngine.isInLowerRightCorner(500f, 500f, 1000f, 1000f))
        assertTrue(WindowsTouchpadEngine.isTouchpadActive(defaults, hasExternalMouse = true))
        assertFalse(WindowsTouchpadEngine.isTouchpadActive(defaults.copy(leaveOnWithMouse = false), hasExternalMouse = true))

        // 6. Windows 11 3-finger & 4-finger gestures (Swipes & Taps)
        val sw3Up = WindowsTouchpadEngine.resolveMultiFingerSwipe(3, TouchpadSwipeDir.UP, defaults) as TouchpadGestureAction.KeyCombo
        assertTrue(sw3Up.meta && sw3Up.vk == 0x09) // Win+Tab
        val sw3Down = WindowsTouchpadEngine.resolveMultiFingerSwipe(3, TouchpadSwipeDir.DOWN, defaults) as TouchpadGestureAction.KeyCombo
        assertTrue(sw3Down.meta && sw3Down.vk == 0x44) // Win+D
        val sw3Right = WindowsTouchpadEngine.resolveMultiFingerSwipe(3, TouchpadSwipeDir.RIGHT, defaults) as TouchpadGestureAction.KeyCombo
        assertTrue(sw3Right.alt && sw3Right.vk == 0x09) // Alt+Tab
        val tap3 = WindowsTouchpadEngine.resolveMultiFingerTap(3, defaults) as TouchpadGestureAction.KeyCombo
        assertTrue(tap3.meta && tap3.vk == 0x53) // Win+S
        val sw4Right = WindowsTouchpadEngine.resolveMultiFingerSwipe(4, TouchpadSwipeDir.RIGHT, defaults) as TouchpadGestureAction.KeyCombo
        assertTrue(sw4Right.ctrl && sw4Right.meta && sw4Right.vk == 0x27) // Ctrl+Win+Right
        val tap4 = WindowsTouchpadEngine.resolveMultiFingerTap(4, defaults) as TouchpadGestureAction.KeyCombo
        assertTrue(tap4.meta && tap4.vk == 0x4E) // Win+N
    }
}
