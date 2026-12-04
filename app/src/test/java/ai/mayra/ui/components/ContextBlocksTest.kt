package com.mayraa.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** The user-message marker counts the context blocks Mayra added to a sent prompt (a plain search, no regex). */
class ContextBlocksTest {

    @Test
    fun countsWholeExpansionTagsOnly() {
        assertEquals(0, countContextBlocks("just a prompt"))
        assertEquals(1, countContextBlocks("<mayra-expansion command=\"\">ctx</mayra-expansion>\nhi"))
        assertEquals(2, countContextBlocks("<mayra-expansion>a</mayra-expansion><mayra-expansion>b</mayra-expansion>"))
        // a longer tag name is another tag (as the old `\b` pattern had it); the closing tag is not counted
        assertEquals(0, countContextBlocks("<mayra-expansions>x</mayra-expansions>"))
        // at the very end, and before a non-word character
        assertEquals(1, countContextBlocks("text <mayra-expansion"))
        assertEquals(1, countContextBlocks("<mayra-expansion-v2>"))
    }
}
