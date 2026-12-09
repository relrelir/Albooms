package com.familytv.tv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * A chomping chaser runs across the screen after a different prey each time, along a new
 * angle and direction every pass. A pass takes up to 6 s, then the screen stays clear for
 * [pauseMs] before the next one. Runs until the overlay is removed. Transparent otherwise.
 */
class ChaseView(
    context: Context,
    private val sizePx: Float,
    private val pauseMs: Long = 15_000,
    private val chasers: List<String> = listOf("🦖"),
    private val prey: List<String> = listOf("🍒", "🍓", "🍌", "🍎", "🍉", "🍇", "🍑", "🐛", "🦋", "🐭", "🍩", "🧁"),
) : View(context) {

    private var chaser = chasers[0]
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = sizePx }
    private val handler = Handler(Looper.getMainLooper())
    private val rnd = Random(System.nanoTime())

    private var animator: ValueAnimator? = null
    private var running = false
    private var preyIndex = rnd.nextInt(prey.size)
    private var lastAngle = Double.NaN

    // Current pass.
    private var active = false
    private var sx = 0f; private var sy = 0f; private var ex = 0f; private var ey = 0f
    private var p = 0f
    private var currentPrey = prey[0]

    private val next = Runnable { startPass() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        handler.postDelayed(next, 600) // first pass right away
    }

    override fun onDetachedFromWindow() {
        running = false
        handler.removeCallbacks(next)
        animator?.removeAllListeners()
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun startPass() {
        if (!running || width == 0) return
        // A new angle each time, clearly different from the last one.
        var angle: Double
        do {
            angle = rnd.nextDouble() * 2 * PI
        } while (!lastAngle.isNaN() && angleGap(angle, lastAngle) < PI / 5)
        lastAngle = angle

        // A line at that angle through a random point in the middle of the screen, from one
        // edge (just off screen) to the other.
        val w = width.toFloat(); val h = height.toFloat()
        val px = w * (0.25f + rnd.nextFloat() * 0.5f)
        val py = h * (0.25f + rnd.nextFloat() * 0.5f)
        val dx = cos(angle).toFloat(); val dy = sin(angle).toFloat()
        val half = hypot(w, h) / 2 + sizePx * 4
        sx = px - dx * half; sy = py - dy * half
        ex = px + dx * half; ey = py + dy * half

        preyIndex = (preyIndex + 1 + rnd.nextInt(prey.size - 1)) % prey.size
        currentPrey = prey[preyIndex]
        chaser = chasers[rnd.nextInt(chasers.size)]

        val ms = (4_000 + rnd.nextInt(2_001)).toLong() // 4–6 s
        active = true
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = LinearInterpolator()
            addUpdateListener { p = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    active = false
                    invalidate()
                    if (running) handler.postDelayed(next, pauseMs)
                }
            })
            start()
        }
    }

    private fun angleGap(a: Double, b: Double): Double {
        val d = abs(a - b) % (2 * PI)
        return if (d > PI) 2 * PI - d else d
    }

    override fun onDraw(canvas: Canvas) {
        if (!active) return
        val len = hypot(ex - sx, ey - sy)
        val ux = (ex - sx) / len; val uy = (ey - sy) / len
        val x = sx + (ex - sx) * p
        val y = sy + (ey - sy) * p
        val gap = sizePx * 2.3f
        val goingRight = ux >= 0
        val deg = Math.toDegrees(kotlin.math.atan2(uy.toDouble(), ux.toDouble())).toFloat()
        val tilt = if (goingRight) deg else deg - 180f
        val fm = paint.fontMetrics
        val base = -(fm.ascent + fm.descent) / 2
        val time = p * 60f

        // Prey in front, with a nervous little hop.
        canvas.save()
        canvas.translate(x, y - abs(sin(time * 1.3f)) * sizePx * 0.25f)
        canvas.rotate(tilt)
        canvas.drawText(currentPrey, 0f, base, paint)
        canvas.restore()

        // Chaser behind, chomping (squash and stretch) and facing where it runs.
        val cx = x - ux * gap
        val cy = y - uy * gap
        val chomp = sin(time * 2.2f)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(tilt)
        // The emoji faces left; mirror it when running right.
        canvas.scale(if (goingRight) -1f else 1f, 1f)
        canvas.scale(1.15f + 0.12f * chomp, 1.15f - 0.12f * chomp)
        canvas.drawText(chaser, 0f, base, paint)
        canvas.restore()
    }
}
