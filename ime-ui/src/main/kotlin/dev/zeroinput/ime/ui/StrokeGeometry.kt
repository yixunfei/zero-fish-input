package dev.zeroinput.ime.ui

/** Removing B replaces A-B-C with the segment A-C. Penalize gaps on otherwise straight runs. */
internal fun pointRemovalCost(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Float {
    val dx = cx - ax
    val dy = cy - ay
    val span = dx * dx + dy * dy
    val x = bx - ax
    val y = by - ay
    // Clamp to the segment so a reversal back toward A is not mistaken for a straight line.
    val t = if (span == 0f) 0f else ((x * dx + y * dy) / span).coerceIn(0f, 1f)
    val ex = x - dx * t
    val ey = y - dy * t
    return ex * ex + ey * ey + span / 1024f
}
