package app.constellarr.tv.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BrandMarkTest {

    @Test
    fun avatarInitialsHandlesMultiWordSingleWordAndBlankNames() {
        assertEquals("LR", avatarInitials("Living Room"))
        assertEquals("AL", avatarInitials("Alice"))
        assertEquals("A", avatarInitials("a"))
        assertEquals("JD", avatarInitials("  Jane   Mary  Doe  "))
        assertEquals("?", avatarInitials("   "))
    }
}
