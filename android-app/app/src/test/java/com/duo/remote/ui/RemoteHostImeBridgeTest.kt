package com.duo.remote.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteHostImeBridgeTest {

    private val s = RemoteImeDiffEngine.SENTINEL

    @Test
    fun `Vietnamese Telex live composing replaces tone cleanly via text_delta`() {
        val d1 = RemoteImeDiffEngine.compute(s, "${s}c", hasComposingSpan = true)
        assertEquals(0, d1.deleteBefore)
        assertEquals("c", d1.insertText)
        assertFalse(d1.needsReset)

        val d2 = RemoteImeDiffEngine.compute("${s}chao", "${s}chào", hasComposingSpan = true)
        assertEquals(2, d2.deleteBefore)
        assertEquals("ào", d2.insertText)
        assertFalse(d2.needsReset)

        val d3 = RemoteImeDiffEngine.compute("${s}chào", "${s}chào ", hasComposingSpan = false)
        assertEquals(0, d3.deleteBefore)
        assertEquals(" ", d3.insertText)
        assertTrue(d3.needsReset)
    }

    @Test
    fun `Backspace on empty sentinel triggers single remote Backspace and resets`() {
        val d = RemoteImeDiffEngine.compute(s, "", hasComposingSpan = false)
        assertEquals(1, d.deleteBefore)
        assertEquals("", d.insertText)
        assertTrue(d.needsReset)
    }

    @Test
    fun `English autocorrect computes minimal backspace and replacement`() {
        val d = RemoteImeDiffEngine.compute("${s}teh", "${s}the ", hasComposingSpan = false)
        assertEquals(2, d.deleteBefore)
        assertEquals("he ", d.insertText)
        assertTrue(d.needsReset)
    }

    @Test
    fun `Emoji UTF-16 surrogate pairs are never split during diff`() {
        val d = RemoteImeDiffEngine.compute("${s}😀", "${s}😁", hasComposingSpan = false)
        assertEquals(2, d.deleteBefore) // full UTF-16 pair
        assertEquals("😁", d.insertText)
    }

    @Test
    fun `Mirrored Windows mode deletes end char without wiping text`() {
        val prev = "${s}c:\\Users\\ADMIN\\D\\"
        val curr = "${s}c:\\Users\\ADMIN\\D"
        val d = RemoteImeDiffEngine.compute(prev, curr, hasComposingSpan = false, mirroredMode = true, prevCaretInBody = 17)
        assertEquals(0, d.caretMoveBefore)
        assertEquals(1, d.deleteBefore)
        assertEquals("", d.insertText)
        assertFalse(d.needsReset)
        assertFalse(d.clearAll)
        assertEquals(16, d.newCaretInBody)
    }

    @Test
    fun `Mirrored Windows mode edits character in the middle with exact caret delta`() {
        val prev = "${s}c:\\Users\\ADMIN\\D\\"
        val curr = "${s}c:\\Users\\ADMI\\D\\"
        // Caret was previously at end (17); deleting 'N' at index 13..14 requires moving left 3 then 1 Backspace
        val d = RemoteImeDiffEngine.compute(prev, curr, hasComposingSpan = false, mirroredMode = true, prevCaretInBody = 17, currCaretInBody = 13)
        assertEquals(-3, d.caretMoveBefore)
        assertEquals(0, d.caretMoveAfter)
        assertEquals(1, d.deleteBefore)
        assertEquals("", d.insertText)
        assertEquals(13, d.newCaretInBody)
        assertFalse(d.needsReset)
    }

    @Test
    fun `Mirrored Windows mode supports Vietnamese Telex mid-sentence without resetting on spaces`() {
        val prev = "${s}xin chao ban"
        val curr = "${s}xin chào ban"
        val d = RemoteImeDiffEngine.compute(prev, curr, hasComposingSpan = true, mirroredMode = true, prevCaretInBody = 8, currCaretInBody = 8)
        assertEquals(0, d.caretMoveBefore)
        assertEquals(0, d.caretMoveAfter)
        assertEquals(2, d.deleteBefore)
        assertEquals("ào", d.insertText)
        assertEquals(8, d.newCaretInBody)
        assertFalse(d.needsReset)

        val dSpace = RemoteImeDiffEngine.compute("${s}xin chào", "${s}xin chào ", hasComposingSpan = false, mirroredMode = true, prevCaretInBody = 8, currCaretInBody = 9)
        assertEquals(0, dSpace.deleteBefore)
        assertEquals(" ", dSpace.insertText)
        assertFalse(dSpace.needsReset)
    }

    @Test
    fun `Mirrored Windows mode Clear button triggers ClearAll for empty or sentinel-only buffer`() {
        val prev = "${s}c:\\Users\\ADMIN\\D\\"
        val dEmpty = RemoteImeDiffEngine.compute(prev, "", hasComposingSpan = false, mirroredMode = true, prevCaretInBody = 17, currCaretInBody = 0)
        assertTrue(dEmpty.clearAll)
        assertTrue(dEmpty.needsReset)

        val dSentinel = RemoteImeDiffEngine.compute(prev, s, hasComposingSpan = false, mirroredMode = true, prevCaretInBody = 17, currCaretInBody = 0)
        assertTrue(dSentinel.clearAll)
        assertFalse(dSentinel.needsReset)

        val dSingle = RemoteImeDiffEngine.compute("${s}c", "", hasComposingSpan = false, mirroredMode = true, prevCaretInBody = 1, currCaretInBody = 0)
        assertFalse(dSingle.clearAll)
        assertEquals(1, dSingle.deleteBefore)
    }

    @Test
    fun `Embedded RDP maps Windows Virtual-Key codes (not PS2 scancodes)`() {
        assertEquals(0x08, com.duo.remote.network.DuoEmbeddedRdpSession.resolveWindowsVk("Backspace"))
        assertEquals(0x0D, com.duo.remote.network.DuoEmbeddedRdpSession.resolveWindowsVk("Enter"))
        assertEquals(0x2E, com.duo.remote.network.DuoEmbeddedRdpSession.resolveWindowsVk("Delete"))
        assertEquals(0x25, com.duo.remote.network.DuoEmbeddedRdpSession.resolveWindowsVk("ArrowLeft"))
        assertEquals(0x27, com.duo.remote.network.DuoEmbeddedRdpSession.resolveWindowsVk("ArrowRight"))
        assertEquals(0x5B, com.duo.remote.network.DuoEmbeddedRdpSession.resolveWindowsVk("Win"))
    }
}
