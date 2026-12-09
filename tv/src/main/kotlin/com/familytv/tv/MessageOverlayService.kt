package com.familytv.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Messages from the PC (the tv-off skill) drawn as a system overlay window, over whatever app is
 * on screen. The window never takes focus or input: the remote keeps working the app underneath,
 * and no key on it (Back, Home, anything) closes or changes the message. Only the PC does:
 * a new message replaces the current one, `--es action clear` removes it, and it goes when its
 * time is up.
 *
 *     adb shell am start-foreground-service -n com.familytv.tv/.MessageOverlayService
 *         --es text64 <UTF-8 text in Base64> --ei seconds 30
 *         [--ez countdown true] [--ez fullscreen true] [--ez timer true] [--ez speak true]
 *
 * Modes: a box at the bottom (default); fullscreen (opaque black, big bold white text);
 * timer (a digital mm:ss countdown in the top-left corner). countdown adds "the TV turns off in
 * m:ss" (the PC script does the turning off). speak also reads the text aloud in Hebrew.
 *
 * Needs the overlay permission, given once from the PC:
 *     adb shell appops set com.familytv.tv SYSTEM_ALERT_WINDOW allow
 * Only adb can start it: the manifest requires a permission that only the shell holds.
 */
class MessageOverlayService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }
    private var overlay: View? = null
    private var tick: Runnable? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (intent == null) return START_NOT_STICKY
        if (intent.getStringExtra(EXTRA_ACTION) == ACTION_CLEAR) {
            finishMessage()
            return START_NOT_STICKY
        }
        val text = readText(intent)
        if (intent.getStringExtra(EXTRA_ANIMATE) == ANIMATE_CHASE) {
            showChase()
            return START_NOT_STICKY
        }
        if (intent.getStringExtra(EXTRA_ANIMATE) == ANIMATE_SURVIVOR) {
            // Same chase, island theme: a contestant after a different survival item each pass.
            showChase(
                chasers = listOf("🏃‍♂️", "🏃‍♀️"),
                prey = listOf("🔥", "🗿", "🥥", "🌴", "🦀", "🐚", "🛶", "🐟", "🍚", "📜", "🏆", "🍌", "🪵", "🏝️"),
            )
            return START_NOT_STICKY
        }
        if (intent.getStringExtra(EXTRA_ANIMATE) == ANIMATE_SPLAT) {
            showSplat(text.ifBlank { "💖" })
            return START_NOT_STICKY
        }
        if (text.isBlank()) {
            if (overlay == null) stopSelf()
            return START_NOT_STICKY
        }
        if (intent.getBooleanExtra(EXTRA_STICKER, false)) {
            // Sticker: a bare emoji/text in the top-left corner, transparent, 1/20 of the screen
            // width, until cleared (or for `seconds` if given).
            val secs = if (intent.hasExtra(EXTRA_SECONDS)) intent.getIntExtra(EXTRA_SECONDS, 0) else 0
            showSticker(text, if (secs > 0) SystemClock.elapsedRealtime() + secs * 1000L else 0L)
            return START_NOT_STICKY
        }
        val seconds = intent.getIntExtra(EXTRA_SECONDS, DEFAULT_SECONDS).coerceIn(1, MAX_SECONDS)
        show(
            text = text,
            endsAt = SystemClock.elapsedRealtime() + seconds * 1000L,
            countdown = intent.getBooleanExtra(EXTRA_COUNTDOWN, false),
            fullscreen = intent.getBooleanExtra(EXTRA_FULLSCREEN, false),
            timer = intent.getBooleanExtra(EXTRA_TIMER, false),
        )
        if (intent.getBooleanExtra(EXTRA_SPEAK, false)) speak(text)
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_MIN),
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun show(text: String, endsAt: Long, countdown: Boolean, fullscreen: Boolean, timer: Boolean) {
        removeOverlay()
        val root = FrameLayout(this)
        val clock: TextView?
        val turnOff: TextView?

        when {
            timer -> {
                val box = column(Gravity.CENTER_HORIZONTAL, roundedBlack(0.85f, 16f), 28, 16)
                clock = label("", 60f, Color.rgb(0xFF, 0x3B, 0x30), Typeface.create(Typeface.MONOSPACE, Typeface.BOLD))
                box.addView(clock)
                box.addView(label(text, 20f, Color.WHITE, Typeface.DEFAULT_BOLD))
                turnOff = null
                root.addView(box, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.LEFT).apply {
                    setMargins(dp(36), dp(36), dp(36), dp(36))
                })
            }
            fullscreen -> {
                root.setBackgroundColor(Color.BLACK)
                val box = column(Gravity.CENTER_HORIZONTAL, null, 64, 0)
                box.addView(label(text, 140f, Color.WHITE, Typeface.DEFAULT_BOLD))
                turnOff = if (countdown) label("", 48f, Color.WHITE, Typeface.DEFAULT_BOLD) else null
                turnOff?.let { box.addView(it, spaced(40)) }
                clock = null
                root.addView(box, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
            }
            else -> {
                val box = column(Gravity.CENTER_HORIZONTAL, roundedBlack(0.85f, 20f), 48, 28)
                box.addView(label(text, 28f, Color.WHITE, Typeface.DEFAULT))
                turnOff = if (countdown) label("", 22f, Color.rgb(0xFF, 0xC8, 0x57), Typeface.DEFAULT) else null
                turnOff?.let { box.addView(it, spaced(12)) }
                clock = null
                root.addView(box, FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    setMargins(dp(64), 0, dp(64), dp(64))
                })
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Never focused: every key on the remote goes to the app underneath. NOT_TOUCHABLE makes
            // Android cap the window at 80% opacity, so the fullscreen slide drops it to be truly
            // black (a TV has no touch screen anyway).
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                (if (fullscreen) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        )
        windowManager.addView(root, params)
        overlay = root

        val update = object : Runnable {
            override fun run() {
                val left = ((endsAt - SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0)
                clock?.text = String.format(Locale.ROOT, "%02d:%02d", left / 60, left % 60)
                turnOff?.text = getString(
                    R.string.message_turning_off,
                    String.format(Locale.ROOT, "%d:%02d", left / 60, left % 60),
                )
                if (SystemClock.elapsedRealtime() >= endsAt) finishMessage() else handler.postDelayed(this, 250)
            }
        }
        tick = update
        update.run()
    }

    private fun showSticker(text: String, endsAt: Long) {
        removeOverlay()
        val metrics = resources.displayMetrics
        val size = maxOf(metrics.widthPixels, metrics.heightPixels) / 20f
        val root = FrameLayout(this)
        val glyph = TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            includeFontPadding = false
            setTextColor(Color.WHITE)
        }
        root.addView(glyph, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.LEFT).apply {
            setMargins(dp(24), dp(24), 0, 0)
        })
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // No KEEP_SCREEN_ON: a sticker must not stop the TV from going to sleep.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        windowManager.addView(root, params)
        overlay = root
        if (endsAt > 0) {
            val end = Runnable { finishMessage() }
            tick = end
            handler.postAtTime(end, endsAt)
        }
    }

    /** A chaser runs after a prey across the screen every 15 s, until cleared. */
    private fun showChase(chasers: List<String>? = null, prey: List<String>? = null) {
        removeOverlay()
        val metrics = resources.displayMetrics
        val size = maxOf(metrics.widthPixels, metrics.heightPixels) / 16f
        val view = if (chasers != null && prey != null) {
            ChaseView(this, size, chasers = chasers, prey = prey)
        } else {
            ChaseView(this, size)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        windowManager.addView(view, params)
        overlay = view
    }

    /** The corner emoji explodes and smears over the screen, then everything goes. */
    private fun showSplat(text: String) {
        removeOverlay()
        val metrics = resources.displayMetrics
        val size = maxOf(metrics.widthPixels, metrics.heightPixels) / 20f
        val view = SplatView(this, text, size, dp(24).toFloat()) { handler.post { finishMessage() } }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        windowManager.addView(view, params)
        overlay = view
    }

    private fun finishMessage() {
        removeOverlay()
        stopSelf()
    }

    private fun removeOverlay() {
        tick?.let { handler.removeCallbacks(it) }
        tick = null
        overlay?.let { runCatching { windowManager.removeView(it) } }
        overlay = null
    }

    private fun speak(text: String) {
        val engine = tts
        if (engine != null && ttsReady) {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE)
            return
        }
        pendingSpeech = text
        if (engine == null) {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.forLanguageTag("he-IL")
                    ttsReady = true
                    pendingSpeech?.let { tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE) }
                    pendingSpeech = null
                }
            }
        }
    }

    override fun onDestroy() {
        removeOverlay()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun readText(intent: Intent): String {
        intent.getStringExtra(EXTRA_TEXT64)?.let { encoded ->
            return try {
                String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8).trim()
            } catch (e: IllegalArgumentException) {
                ""
            }
        }
        return intent.getStringExtra(EXTRA_TEXT)?.trim().orEmpty()
    }

    // --- small view helpers ---

    private val wrap = FrameLayout.LayoutParams.WRAP_CONTENT

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun column(gravity: Int, bg: GradientDrawable?, padH: Int, padV: Int) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            this.gravity = gravity
            background = bg
            setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
        }

    private fun label(text: String, sp: Float, color: Int, face: Typeface) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = face
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
    }

    private fun spaced(topDp: Int) =
        LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(topDp) }

    private fun roundedBlack(alpha: Float, radiusDp: Float) = GradientDrawable().apply {
        setColor(Color.argb((alpha * 255).toInt(), 0, 0, 0))
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val ACTION_CLEAR = "clear"
        const val EXTRA_TEXT64 = "text64"
        const val EXTRA_TEXT = "text"
        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_COUNTDOWN = "countdown"
        const val EXTRA_FULLSCREEN = "fullscreen"
        const val EXTRA_TIMER = "timer"
        const val EXTRA_SPEAK = "speak"
        const val EXTRA_STICKER = "sticker"
        const val EXTRA_ANIMATE = "animate"
        const val ANIMATE_SPLAT = "splat"
        const val ANIMATE_CHASE = "chase"
        const val ANIMATE_SURVIVOR = "survivor"
        const val DEFAULT_SECONDS = 15
        const val MAX_SECONDS = 3600
        private const val CHANNEL = "messages"
        private const val NOTIFICATION_ID = 7
        private const val UTTERANCE = "familytv-message"

        /** Passes a message intent's extras on to the service (used by MessageActivity). */
        fun forward(context: Context, from: Intent) {
            val i = Intent(context, MessageOverlayService::class.java)
            from.extras?.let { i.putExtras(it) }
            context.startForegroundService(i)
        }
    }
}
