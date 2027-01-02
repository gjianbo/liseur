// FORK(gjianbo/liseur): PDF margin crop preferences, kept beside the PDF tone settings.
package com.chmouel.liseur.data.settings

/** Stable preference values for the PDF margin crop, independent of control order. */
internal object PdfCropMode {
    const val OFF = 0
    const val AUTO = 1
    const val MANUAL = 2

    fun valid(value: Int?): Int = value?.takeIf { it in OFF..MANUAL } ?: AUTO
}

/** Page zoom for fixed-layout PDF reading: the reader's answer to a font-size control. */
internal object PdfZoom {
    const val MIN = 1f
    const val MAX = 2.5f
    const val DEFAULT = 1f
    const val STEP = 0.1f

    fun valid(value: Float?): Float =
        if (value == null || !value.isFinite()) DEFAULT else value.coerceIn(MIN, MAX)
}

/**
 * Extra margins trimmed by hand on top of the detected content box. Values are
 * fractions of the page (0..1); zero means no extra trim.
 */
data class PdfCropInsets(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
) {
    fun sanitized(): PdfCropInsets {
        fun clean(value: Float): Float {
            if (!value.isFinite()) return 0f
            return value.coerceIn(0f, MAX_INSET)
        }
        return PdfCropInsets(clean(left), clean(top), clean(right), clean(bottom))
    }

    val isZero: Boolean get() = left == 0f && top == 0f && right == 0f && bottom == 0f

    companion object {
        /** The most one edge may be trimmed by hand. */
        const val MAX_INSET = 0.2f
        val ZERO = PdfCropInsets()
    }
}
