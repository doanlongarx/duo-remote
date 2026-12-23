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
}
