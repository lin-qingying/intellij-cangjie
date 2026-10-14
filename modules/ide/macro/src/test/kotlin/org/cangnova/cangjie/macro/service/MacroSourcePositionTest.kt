package org.cangnova.cangjie.macro.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacroSourcePositionTest {
    @Test
    fun utf8ByteColumnsMapToUtf16ColumnsAcrossMultibyteAndSupplementaryCharacters() {
        val line = "a汉😀z"

        assertEquals(1, MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(line, 1))
        assertEquals(2, MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(line, 2))
        assertEquals(2, MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(line, 4))
        assertEquals(3, MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(line, 5))
        assertEquals(3, MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(line, 8))
        assertEquals(5, MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(line, 9))
        assertEquals(6, MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(line, 10))
        assertEquals(10, MacroSourcePosition.utf8ByteColumnFromUtf16Column(line, 6))
    }

    @Test
    fun sourceSnapshotBecomesPermanentlyStaleAfterAnyDocumentEdit() {
        val snapshot = MacroSourceSnapshotValidity(expectedModificationStamp = 12L)

        snapshot.observe(12L)
        assertFalse(snapshot.isStale)

        snapshot.observe(13L)
        assertTrue(snapshot.isStale)

        snapshot.observe(12L)
        assertTrue(snapshot.isStale)
    }
}
