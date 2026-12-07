package org.quesel.core.vision

/** Axis-aligned box in image pixels (left, top, right, bottom). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val area get() = (width.coerceAtLeast(0f) * height.coerceAtLeast(0f))
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float, pad: Float = 0f) =
        x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad

    fun clamp(width: Int, height: Int) = Box(
        left.coerceIn(0f, width - 1f), top.coerceIn(0f, height - 1f),
        right.coerceIn(left + 1f, width.toFloat()), bottom.coerceIn(top + 1f, height.toFloat()))

    fun iou(o: Box): Float {
        val w = minOf(right, o.right) - maxOf(left, o.left)
        val h = minOf(bottom, o.bottom) - maxOf(top, o.top)
        if (w <= 0f || h <= 0f) return 0f
        val i = w * h
        return i / (area + o.area - i).coerceAtLeast(1e-6f)
    }

    fun toFloatArray() = floatArrayOf(left, top, right, bottom)

    companion object {
        fun of(a: FloatArray) = Box(a[0], a[1], a[2], a[3])
    }
}
