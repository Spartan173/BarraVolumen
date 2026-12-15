package com.usuario.barravolumen

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs

class VolumeOverlayService : Service() {

    companion object {
        const val ACTION_REFRESH = "com.usuario.barravolumen.ACTION_REFRESH"
        private const val CHANNEL_ID = "barra_volumen_channel"
        private const val NOTIF_ID = 1001
    }

    private lateinit var windowManager: WindowManager
    private lateinit var audioManager: AudioManager
    private lateinit var prefs: PrefsManager
    private val handler = Handler(Looper.getMainLooper())

    private var mainContainer: FrameLayout? = null
    private var mainParams: WindowManager.LayoutParams? = null
    private var barView: View? = null
    private var indicatorView: GestureIndicatorView? = null

    private var panelContainer: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var isPanelOpen = false
    private var lastImeHeightPx = 0

    private enum class TouchMode {
        IDLE, VOLUME_READY, VOLUME_SLIDING, ARROW_CHARGING, REPOSITIONING
    }

    private var currentMode = TouchMode.IDLE
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastSlideY = 0f
    private var initialWindowY = 0
    private var arrowChargeStartMs = 0L
    private var arrowProgress = 0f
    private var volumeAccumulator = 0f

    private val fadeRunnable = Runnable {
        if (!isPanelOpen && currentMode == TouchMode.IDLE) {
            mainContainer?.animate()?.alpha(prefs.idleAlpha)?.setDuration(220)?.start()
        }
    }

    private val closePanelRunnable = Runnable {
        hideMultiChannelPanel()
    }

    private val startArrowModeRunnable = Runnable {
        if (currentMode == TouchMode.VOLUME_READY) {
            currentMode = TouchMode.ARROW_CHARGING
            arrowChargeStartMs = System.currentTimeMillis()
            arrowProgress = 0f
            triggerHaptic(singlePulse = true)
            indicatorView?.updateState(
                mode = GestureIndicatorView.Mode.ARROW,
                percent = 0,
                progress = 0f,
                baseColor = prefs.getBarColorInt(),
                isRightSide = prefs.isRightSide
            )
            handler.post(arrowProgressTicker)
        }
    }

    private val arrowProgressTicker = object : Runnable {
        override fun run() {
            if (currentMode != TouchMode.ARROW_CHARGING) return
            val elapsed = System.currentTimeMillis() - arrowChargeStartMs
            arrowProgress = (elapsed / 500f).coerceIn(0f, 1f)
            indicatorView?.updateState(
                mode = GestureIndicatorView.Mode.ARROW,
                percent = 0,
                progress = arrowProgress,
                baseColor = prefs.getBarColorInt(),
                isRightSide = prefs.isRightSide
            )
            if (arrowProgress < 1f) {
                handler.postDelayed(this, 16L)
            }
        }
    }

    private val startRepositionModeRunnable = Runnable {
        if (currentMode == TouchMode.ARROW_CHARGING) {
            currentMode = TouchMode.REPOSITIONING
            handler.removeCallbacks(arrowProgressTicker)
            triggerHaptic(singlePulse = false)
            indicatorView?.updateState(
                mode = GestureIndicatorView.Mode.REPOSITION,
                percent = 0,
                progress = 1f,
                baseColor = prefs.getBarColorInt(),
                isRightSide = prefs.isRightSide
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        prefs = PrefsManager(this)
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())
        buildMainOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!prefs.isEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REFRESH) {
            rebuildMainOverlay()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        removeMainOverlay()
        hideMultiChannelPanel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Barra Lateral de Volumen",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mantiene activa la barra lateral flotante de volumen"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Barra de Volumen activa")
            .setContentText("Toca para ajustar tamaño, color o posición")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    private fun getScreenDimensions(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun rebuildMainOverlay() {
        hideMultiChannelPanel()
        removeMainOverlay()
        buildMainOverlay()
    }

    private fun removeMainOverlay() {
        mainContainer?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        mainContainer = null
        mainParams = null
        barView = null
        indicatorView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMainOverlay() {
        val (screenW, screenH) = getScreenDimensions()
        val barWidthPx = prefs.mmToPx(prefs.widthMm)
        val barLengthPx = prefs.cmToPx(prefs.lengthCm)
        val touchMarginPx = prefs.mmToPx(5.0f).coerceAtLeast(barWidthPx)
        val indicatorAreaHeightPx = prefs.mmToPx(7.5f)
        val indicatorAreaWidthPx = prefs.mmToPx(13.0f).coerceAtLeast(touchMarginPx)

        val totalWidthPx = indicatorAreaWidthPx
        val totalHeightPx = indicatorAreaHeightPx + barLengthPx

        val container = FrameLayout(this).apply {
            alpha = 1.0f
            setOnApplyWindowInsetsListener { _, insets ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                    if (imeBottom != lastImeHeightPx) {
                        lastImeHeightPx = imeBottom
                        applyKeyboardAvoidance()
                    }
                }
                insets
            }
        }

        val indicator = GestureIndicatorView(this).apply {
            layoutParams = FrameLayout.LayoutParams(indicatorAreaWidthPx, indicatorAreaHeightPx).apply {
                gravity = Gravity.TOP or (if (prefs.isRightSide) Gravity.END else Gravity.START)
            }
        }
        container.addView(indicator)

        val barColor = prefs.getBarColorInt()
        val cornerRadius = prefs.mmToPx(1.2f).toFloat()
        val barDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(barColor)
            this.cornerRadius = cornerRadius
            setStroke(
                1,
                if (prefs.colorChoice == "WHITE") Color.parseColor("#55000000") else Color.parseColor("#33FFFFFF")
            )
        }

        val bar = View(this).apply {
            background = barDrawable
            layoutParams = FrameLayout.LayoutParams(barWidthPx, barLengthPx).apply {
                gravity = Gravity.BOTTOM or (if (prefs.isRightSide) Gravity.END else Gravity.START)
            }
        }
        container.addView(bar)

        val touchZone = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
