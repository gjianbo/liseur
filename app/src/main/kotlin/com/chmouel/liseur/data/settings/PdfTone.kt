package com.chmouel.liseur.data.settings

/** Stable preference values, independent of the order of the display controls. */
internal object PdfTone {
    const val ORIGINAL = 0
    const val NIGHT = 1
    const val SEPIA = 2
    const val FOLLOW_APP = 3
    const val SMART = 4

    fun valid(value: Int?) = value?.takeIf { it in ORIGINAL..SMART } ?: FOLLOW_APP

    fun resolve(choice: Int, dark: Boolean): Int = when (valid(choice)) {
        FOLLOW_APP -> if (dark) SMART else ORIGINAL
        else -> choice
    }
}
