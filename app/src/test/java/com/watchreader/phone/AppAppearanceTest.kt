package com.watchreader.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAppearanceTest {
    @Test fun existingAndUnknownPreferencesKeepSolidSurfaces() {
        assertEquals(AppAppearance.SOLID, AppAppearance.normalizeStyle(null))
        assertEquals(AppAppearance.SOLID, AppAppearance.normalizeStyle("unknown"))
        assertFalse(AppAppearance.usesGlass(AppAppearance.SOLID, 34))
    }

    @Test fun selectedGlassFallsBackBelowShaderApiWithoutChangingReaderPalette() {
        assertEquals(AppAppearance.LIQUID_GLASS, AppAppearance.normalizeStyle(AppAppearance.LIQUID_GLASS))
        assertFalse(AppAppearance.usesGlass(AppAppearance.LIQUID_GLASS, 32))
        assertTrue(AppAppearance.usesGlass(AppAppearance.LIQUID_GLASS, 33))
        assertTrue(AppAppearance.usesGlass(AppAppearance.LIQUID_GLASS, 34))
        assertFalse(AppAppearance.usesBlur(true, 30))
        assertFalse(AppAppearance.usesBlur(true, 31))
        assertFalse(AppAppearance.usesBlur(true, 32))
        assertTrue(AppAppearance.usesBlur(true, 33))
        assertFalse(AppAppearance.usesBlur(false, 34))
        assertFalse(ReadingAppearance.themeOptions.any { it.key == AppAppearance.LIQUID_GLASS })
    }
}
