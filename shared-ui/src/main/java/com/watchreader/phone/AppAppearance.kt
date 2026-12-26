package com.watchreader.phone

/** Surface material is independent of the reader's paper palette. */
internal object AppAppearance {
    const val KEY_STYLE = "appVisualStyle"
    const val SOLID = "solid"
    const val LIQUID_GLASS = "liquid_glass"
    const val DEFAULT_STYLE = SOLID
    const val KEY_BLUR = "appScrollEdgeBlur"
    const val DEFAULT_BLUR = false

    fun normalizeStyle(value: String?): String =
        if (value == LIQUID_GLASS) LIQUID_GLASS else SOLID

    fun usesGlass(value: String?, sdk: Int): Boolean =
        normalizeStyle(value) == LIQUID_GLASS && sdk >= 33

    fun usesBlur(requested: Boolean, sdk: Int): Boolean = requested && sdk >= 33
}
