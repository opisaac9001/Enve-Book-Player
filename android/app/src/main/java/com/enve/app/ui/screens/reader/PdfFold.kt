package com.enve.app.ui.screens.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs

internal data class PdfFoldLeaf(val bounds: Rect, val freeOnRight: Boolean) {
    val hingeX: Float get() = if (freeOnRight) bounds.left else bounds.right
    val freeX: Float get() = if (freeOnRight) bounds.right else bounds.left

    fun corner(grabY: Float): Offset = Offset(freeX, if (grabY < bounds.center.y) bounds.top else bounds.bottom)

    fun turned(corner: Offset): Offset = Offset(2f * hingeX - corner.x, corner.y)
}

internal data class PdfFoldFrame(
    val flap: List<Offset>,
    val back: List<Offset>,
    val origin: Offset,
    val normal: Offset,
    val progress: Float,
)

internal object PdfFold {
    const val EDGE_FRACTION = 0.28f
    const val FLING_PX_PER_S = 900f

    fun grabsFreeEdge(leaf: PdfFoldLeaf, point: Offset): Boolean {
        if (point.y !in leaf.bounds.top..leaf.bounds.bottom) return false
        val reach = leaf.bounds.width * EDGE_FRACTION
        return abs(point.x - leaf.freeX) <= reach && point.x in (leaf.bounds.left - reach)..(leaf.bounds.right + reach)
    }

    fun constrain(leaf: PdfFoldLeaf, corner: Offset, touch: Offset): Offset {
        val hinge = Offset(leaf.hingeX, corner.y)
        val delta = touch - hinge
        val distance = delta.getDistance()
        val limit = leaf.bounds.width
        return if (distance <= limit || distance == 0f) touch else hinge + delta * (limit / distance)
    }

    fun progress(leaf: PdfFoldLeaf, corner: Offset, touch: Offset): Float {
        val sign = if (leaf.freeOnRight) 1f else -1f
        return ((corner.x - touch.x) * sign / (2f * leaf.bounds.width)).coerceIn(0f, 1f)
    }

    fun frame(leaf: PdfFoldLeaf, corner: Offset, touch: Offset): PdfFoldFrame? {
        val towardCorner = corner - touch
        val length = towardCorner.getDistance()
        if (length < 0.5f) return null
        val normal = towardCorner / length
        val origin = (corner + touch) / 2f
        val rect = listOf(
            Offset(leaf.bounds.left, leaf.bounds.top),
            Offset(leaf.bounds.right, leaf.bounds.top),
            Offset(leaf.bounds.right, leaf.bounds.bottom),
            Offset(leaf.bounds.left, leaf.bounds.bottom),
        )
        val flap = clip(rect, origin, normal)
        if (flap.size < 3) return null
        return PdfFoldFrame(flap, flap.map { reflect(it, origin, normal) }, origin, normal, progress(leaf, corner, touch))
    }

    fun clip(polygon: List<Offset>, origin: Offset, normal: Offset): List<Offset> {
        val result = ArrayList<Offset>(polygon.size + 2)
        polygon.indices.forEach { i ->
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val da = side(a, origin, normal)
            val db = side(b, origin, normal)
            if (da >= 0f) result += a
            if ((da >= 0f) != (db >= 0f)) result += a + (b - a) * (da / (da - db))
        }
        return result
    }

    fun reflect(point: Offset, origin: Offset, normal: Offset): Offset = point - normal * (2f * side(point, origin, normal))

    fun shouldComplete(progress: Float, velocityX: Float, freeOnRight: Boolean): Boolean {
        val towardHinge = if (freeOnRight) -velocityX else velocityX
        return when {
            towardHinge > FLING_PX_PER_S -> true
            towardHinge < -FLING_PX_PER_S -> false
            else -> progress >= 0.5f
        }
    }

    fun backMatrix(hingeX: Float, origin: Offset, normal: Offset): FloatArray {
        val a = normal.x
        val b = normal.y
        val d = origin.x * a + origin.y * b
        val r00 = 1f - 2f * a * a
        val r01 = -2f * a * b
        val r11 = 1f - 2f * b * b
        return floatArrayOf(
            -r00, r01, 2f * hingeX * r00 + 2f * a * d,
            -r01, r11, 2f * hingeX * r01 + 2f * b * d,
            0f, 0f, 1f,
        )
    }

    fun apply(matrix: FloatArray, point: Offset): Offset = Offset(
        matrix[0] * point.x + matrix[1] * point.y + matrix[2],
        matrix[3] * point.x + matrix[4] * point.y + matrix[5],
    )

    private fun side(point: Offset, origin: Offset, normal: Offset): Float =
        (point.x - origin.x) * normal.x + (point.y - origin.y) * normal.y
}
