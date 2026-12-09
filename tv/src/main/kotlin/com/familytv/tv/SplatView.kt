package com.familytv.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The corner emoji swells, explodes into drops that fly across the screen leaving smeared
 * streaks, the drops drip down, and everything fades away. Calls [onDone] at the end.
 * Transparent everywhere else, so the show underneath stays visible.
 */
class SplatView(
    context: Context,
    private val emoji: String,
    private val sizePx: Float,
    private val marginPx: Float,
    private val onDone: () -> Unit,
) : View(context) {

    private class Drop(
        val angle: Double, val dist: Float, val r: Float, val color: Int,
        val drip: Float, val speed: Float,
    )

    private val colors = intArrayOf(
        Color.rgb(0xFF, 0x2D, 0x78), Color.rgb(0xFF, 0x5F, 0xA2), Color.rgb(0xE0, 0x11, 0x5F),
        Color.rgb(0xFF, 0x8D, 0xC7), Color.rgb(0xD6, 0x00, 0x4C),
    )
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var drops: List<Drop> = emptyList()
    private var t = 0f // ms since start
    private var animator: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator = ValueAnimator.ofFloat(0f, TOTAL).apply {
            duration = TOTAL.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { onDone() }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.removeAllListeners()
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun makeDrops(w: Int, h: Int): List<Drop> {
        val rnd = Random(System.nanoTime())
        val reach = hypot(w.toFloat(), h.toFloat())
        return List(70) {
            // Mostly towards the screen (right and down), a few back over the corner.
            val angle = -0.25 + rnd.nextDouble() * (PI / 2 + 0.5)
            Drop(
                angle = angle,
                dist = reach * (0.08f + rnd.nextFloat() * 0.72f),
                r = sizePx * (0.12f + rnd.nextFloat() * 0.45f),
                color = colors[rnd.nextInt(colors.size)],
                drip = h * (0.03f + rnd.nextFloat() * 0.22f),
                speed = 0.7f + rnd.nextFloat() * 0.6f,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (drops.isEmpty()) drops = makeDrops(width, height)
        val cx = marginPx + sizePx / 2
        val cy = marginPx + sizePx / 2
        val fade = if (t > FADE_AT) 1f - min(1f, (t - FADE_AT) / (TOTAL - FADE_AT)) else 1f
        val alpha = (255 * fade).toInt()

        // 1. The heart swells and wobbles, about to burst.
        if (t < BURST) {
            val p = t / BURST
            val scale = 1f + 2.2f * p * p
            val wobble = sin(p * 28f) * 0.08f * p
            textPaint.textSize = sizePx * (scale + wobble)
            textPaint.alpha = 255
            val fm = textPaint.fontMetrics
            canvas.drawText(emoji, cx + sizePx * p, cy + sizePx * p - (fm.ascent + fm.descent) / 2, textPaint)
            return
        }

        // 2. A quick pink flash at the burst point.
        val since = t - BURST
        val ox = cx + sizePx
        val oy = cy + sizePx
        if (since < 220) {
            val f = since / 220f
            fill.color = Color.rgb(0xFF, 0xB3, 0xD1)
            fill.alpha = (200 * (1 - f)).toInt()
            canvas.drawCircle(ox, oy, sizePx * (1.5f + 4f * f), fill)
        }

        // 3. Drops fly out leaving smeared streaks, then drip down.
        for (d in drops) {
            val fly = min(1f, since * d.speed / FLY)
            val e = 1f - (1f - fly) * (1f - fly) * (1f - fly) // ease out
            val dx = cos(d.angle).toFloat()
            val dy = sin(d.angle).toFloat()
            val x = ox + dx * d.dist * e
            val y = oy + dy * d.dist * e
            val tail = max(0f, e - 0.45f)

            stroke.color = d.color
            stroke.alpha = (alpha * 0.75f).toInt()
            stroke.strokeWidth = d.r * 1.1f
            canvas.drawLine(ox + dx * d.dist * tail, oy + dy * d.dist * tail, x, y, stroke)

            fill.color = d.color
            fill.alpha = alpha
            canvas.drawCircle(x, y, d.r * (0.7f + 0.5f * e), fill)

            if (fly >= 1f) {
                val landed = since - FLY / d.speed
                val dp = min(1f, max(0f, landed / DRIP))
                val len = d.drip * (1f - (1f - dp) * (1f - dp))
                if (len > 0f) {
                    stroke.alpha = alpha
                    stroke.strokeWidth = d.r * 0.55f
                    canvas.drawLine(x, y, x, y + len, stroke)
                    canvas.drawCircle(x, y + len, d.r * 0.38f, fill)
                }
            }
        }
    }

    companion object {
        private const val BURST = 800f   // swelling
        private const val FLY = 450f     // drops in the air
        private const val DRIP = 1700f   // dripping down
        private const val FADE_AT = 3300f
        private const val TOTAL = 4300f
    }
}
