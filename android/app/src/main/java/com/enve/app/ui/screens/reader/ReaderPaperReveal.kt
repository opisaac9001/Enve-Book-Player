package com.enve.app.ui.screens.reader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RenderNode
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.annotation.RequiresApi
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.core.animation.doOnEnd
import androidx.core.view.allViews
import kotlin.math.hypot
import kotlin.math.max

internal val LocalPaperReveal = staticCompositionLocalOf<((Offset) -> Unit)?> { null }

internal fun revealPaper(host: ViewGroup, origin: Offset, quiet: Boolean) {
    if (Build.VERSION.SDK_INT < 29 || !host.isLaidOut || !host.isHardwareAccelerated || !ValueAnimator.areAnimatorsEnabled()) return
    val page = host.allViews.filterIsInstance<WebView>().firstOrNull { it.isShown } ?: return
    val location = IntArray(2)
    host.getLocationOnScreen(location)
    val center = origin - Offset(location[0].toFloat(), location[1].toFloat())
    PaperSnapshot(host, center, quiet).showUntilDrawn(page)
}

@RequiresApi(29)
@SuppressLint("ViewConstructor")
private class PaperSnapshot(
    private val host: ViewGroup,
    private val center: Offset,
    private val quiet: Boolean,
) : View(host.context) {
    private val paper = RenderNode("Previous page")
    private val opening = Path()
    private var radius = 0f
    private val startReveal = Runnable { animateReveal() }

    fun showUntilDrawn(page: WebView) {
        layout(0, 0, host.width, host.height)
        paper.setPosition(0, 0, width, height)
        val canvas = paper.beginRecording()
        try {
            host.draw(canvas)
        } finally {
            paper.endRecording()
        }
        host.overlay.add(this)
        postOnAnimation {
            if (!isAttachedToWindow) return@postOnAnimation
            page.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    removeCallbacks(startReveal)
                    postOnAnimation(startReveal)
                }
            })
            postDelayed(startReveal, 450L)
        }
    }

    private var started = false

    private fun animateReveal() {
        if (started || !isAttachedToWindow) return
        started = true
        val distance = hypot(max(center.x, width - center.x), max(center.y, height - center.y))
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (quiet) 130 else 340
            addUpdateListener {
                val progress = it.animatedValue as Float
                if (quiet) alpha = 1f - progress else radius = distance * progress
                invalidate()
            }
            doOnEnd {
                host.overlay.remove(this@PaperSnapshot)
                paper.discardDisplayList()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated || width != host.width || height != host.height) return
        opening.rewind()
        opening.addCircle(center.x, center.y, radius, Path.Direction.CW)
        canvas.clipOutPath(opening)
        canvas.drawRenderNode(paper)
    }
}
