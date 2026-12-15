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
            layoutParams = FrameLayout.LayoutParams(touchMarginPx, barLengthPx).apply {
                gravity = Gravity.BOTTOM or (if (prefs.isRightSide) Gravity.END else Gravity.START)
            }
        }
        container.addView(touchZone)

        val savedTopY = (screenH * prefs.verticalFraction).toInt()
        val initialWindowTopY = (savedTopY - indicatorAreaHeightPx).coerceIn(0, (screenH - totalHeightPx).coerceAtLeast(0))

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            totalWidthPx,
            totalHeightPx,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (prefs.isRightSide) screenW - totalWidthPx else 0
            y = initialWindowTopY
        }

        touchZone.setOnTouchListener { _, event ->
            handleBarTouch(event, barLengthPx, indicatorAreaHeightPx, totalWidthPx, totalHeightPx)
            true
        }

        mainContainer = container
        mainParams = params
        barView = bar
        indicatorView = indicator

        windowManager.addView(container, params)
        scheduleFadeOut()
    }


    private fun handleBarTouch(
        event: MotionEvent,
        barLengthPx: Int,
        indicatorAreaHeightPx: Int,
        totalWidthPx: Int,
        totalHeightPx: Int
    ) {
        val (screenW, screenH) = getScreenDimensions()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(fadeRunnable)
                handler.removeCallbacks(startArrowModeRunnable)
                handler.removeCallbacks(startRepositionModeRunnable)
                handler.removeCallbacks(arrowProgressTicker)

                mainContainer?.animate()?.cancel()
                mainContainer?.alpha = 1.0f

                downRawX = event.rawX
                downRawY = event.rawY
                lastSlideY = event.rawY
                initialWindowY = mainParams?.y ?: 0
                volumeAccumulator = 0f
                currentMode = TouchMode.VOLUME_READY

                val currentPct = getVolumePercent(AudioManager.STREAM_MUSIC)
                indicatorView?.updateState(
                    mode = GestureIndicatorView.Mode.PERCENT,
                    percent = currentPct,
                    progress = 0f,
                    baseColor = prefs.getBarColorInt(),
                    isRightSide = prefs.isRightSide
                )

                handler.postDelayed(startArrowModeRunnable, 500L)
                handler.postDelayed(startRepositionModeRunnable, 1000L)
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                val moveThreshold = prefs.mmToPx(1.8f).toFloat()

                when (currentMode) {
                    TouchMode.VOLUME_READY -> {
                        if (abs(dy) > moveThreshold && abs(dy) >= abs(dx)) {
                            currentMode = TouchMode.VOLUME_SLIDING
                            handler.removeCallbacks(startArrowModeRunnable)
                            handler.removeCallbacks(startRepositionModeRunnable)
                            adjustStreamByDeltaY(AudioManager.STREAM_MUSIC, event.rawY - lastSlideY, barLengthPx)
                            lastSlideY = event.rawY
                        }
                    }

                    TouchMode.VOLUME_SLIDING -> {
                        adjustStreamByDeltaY(AudioManager.STREAM_MUSIC, event.rawY - lastSlideY, barLengthPx)
                        lastSlideY = event.rawY
                    }

                    TouchMode.ARROW_CHARGING -> {
                        val inwardDrag = if (prefs.isRightSide) -dx else dx
                        val inwardTriggerPx = prefs.mmToPx(5.5f).toFloat()
                        if (inwardDrag >= inwardTriggerPx) {
                            handler.removeCallbacks(startRepositionModeRunnable)
                            handler.removeCallbacks(arrowProgressTicker)
                            currentMode = TouchMode.IDLE
                            indicatorView?.clear()
                            showMultiChannelPanel()
                        }
                    }

                    TouchMode.REPOSITIONING -> {
                        val p = mainParams ?: return
                        val newX = (if (prefs.isRightSide) {
                            screenW - totalWidthPx + dx.toInt()
                        } else {
                            dx.toInt()
                        }).coerceIn(0, (screenW - totalWidthPx).coerceAtLeast(0))

                        val newY = (initialWindowY + dy.toInt()).coerceIn(0, (screenH - totalHeightPx).coerceAtLeast(0))
                        p.x = newX
                        p.y = newY
                        windowManager.updateViewLayout(mainContainer, p)
                    }

                    TouchMode.IDLE -> Unit
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(startArrowModeRunnable)
                handler.removeCallbacks(startRepositionModeRunnable)
                handler.removeCallbacks(arrowProgressTicker)

                if (currentMode == TouchMode.REPOSITIONING) {
                    val p = mainParams
                    if (p != null) {
                        val centerX = p.x + totalWidthPx / 2
                        val snapRight = centerX >= screenW / 2
                        prefs.isRightSide = snapRight

                        val barTopY = (p.y + indicatorAreaHeightPx).coerceIn(0, screenH)
                        prefs.verticalFraction = (barTopY.toFloat() / screenH.toFloat()).coerceIn(0.05f, 0.90f)
                        rebuildMainOverlay()
                        return
                    }
                }

                currentMode = TouchMode.IDLE
                indicatorView?.clear()
                scheduleFadeOut()
            }
        }
    }

    private fun adjustStreamByDeltaY(stream: Int, deltaY: Float, barLengthPx: Int): Int {
        val maxVol = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
        val currentVol = audioManager.getStreamVolume(stream)
        val stepsDelta = (-deltaY / barLengthPx.toFloat()) * maxVol.toFloat()
        volumeAccumulator += stepsDelta

        val wholeSteps = volumeAccumulator.toInt()
        if (wholeSteps != 0) {
            volumeAccumulator -= wholeSteps
            val targetVol = (currentVol + wholeSteps).coerceIn(0, maxVol)
            if (targetVol != currentVol) {
                audioManager.setStreamVolume(stream, targetVol, 0)
            }
        }

        val updatedPct = getVolumePercent(stream)
        if (currentMode == TouchMode.VOLUME_SLIDING || currentMode == TouchMode.VOLUME_READY) {
            indicatorView?.updateState(
                mode = GestureIndicatorView.Mode.PERCENT,
                percent = updatedPct,
                progress = 0f,
                baseColor = prefs.getBarColorInt(),
                isRightSide = prefs.isRightSide
            )
        }
        return updatedPct
    }

    private fun getVolumePercent(stream: Int): Int {
        val max = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
        val cur = audioManager.getStreamVolume(stream)
        return ((cur.toFloat() / max.toFloat()) * 100f).toInt().coerceIn(0, 100)
    }

    private fun scheduleFadeOut() {
        handler.removeCallbacks(fadeRunnable)
        handler.postDelayed(fadeRunnable, 1000L)
    }

    private fun applyKeyboardAvoidance() {
        val p = mainParams ?: return
        val container = mainContainer ?: return
        val (_, screenH) = getScreenDimensions()
        val indicatorAreaHeightPx = prefs.mmToPx(7.5f)
        val barLengthPx = prefs.cmToPx(prefs.lengthCm)
        val totalHeightPx = indicatorAreaHeightPx + barLengthPx
        val assignedWindowY = ((screenH * prefs.verticalFraction).toInt() - indicatorAreaHeightPx)
            .coerceIn(0, (screenH - totalHeightPx).coerceAtLeast(0))

        if (lastImeHeightPx <= 0) {
            p.y = assignedWindowY
            windowManager.updateViewLayout(container, p)
            return
        }

        val clearancePx = prefs.cmToPx(1.0f)
        val imeTopY = screenH - lastImeHeightPx
        val maxAllowedBottomY = imeTopY - clearancePx
        val assignedBottomY = assignedWindowY + totalHeightPx

        p.y = if (assignedBottomY > maxAllowedBottomY) {
            (maxAllowedBottomY - totalHeightPx).coerceAtLeast(0)
        } else {
            assignedWindowY
        }
        windowManager.updateViewLayout(container, p)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showMultiChannelPanel() {
        if (isPanelOpen) {
            resetPanelAutoClose()
            return
        }

        val (_, screenH) = getScreenDimensions()
        val barWidthPx = prefs.mmToPx(prefs.widthMm)
        val barLengthPx = prefs.cmToPx(prefs.lengthCm)
        val colWidthPx = prefs.mmToPx(8.5f).coerceAtLeast(barWidthPx + prefs.mmToPx(4f))
        val barColor = prefs.getBarColorInt()
        val cornerRadius = prefs.mmToPx(1.2f).toFloat()

        val channels = listOf(
            Triple(AudioManager.STREAM_MUSIC, android.R.drawable.ic_media_play, "Multimedia"),
            Triple(AudioManager.STREAM_RING, android.R.drawable.ic_lock_silent_mode_off, "Timbre"),
            Triple(AudioManager.STREAM_NOTIFICATION, android.R.drawable.ic_popup_reminder, "Notificaciones"),
            Triple(AudioManager.STREAM_ALARM, android.R.drawable.ic_lock_idle_alarm, "Alarma"),
            Triple(AudioManager.STREAM_VOICE_CALL, android.R.drawable.stat_sys_phone_call, "Llamada")
        )

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val pad = prefs.mmToPx(2.0f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC141416"))
                this.cornerRadius = prefs.mmToPx(2.5f).toFloat()
                setStroke(1, Color.parseColor("#33FFFFFF"))
            }
        }

        for ((stream, iconRes, desc) in channels) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(colWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(Color.WHITE)
                contentDescription = desc
                val iconSize = prefs.mmToPx(4.0f)
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }

            val pctLabel = TextView(this).apply {
                text = "${getVolumePercent(stream)}%"
                setTextColor(Color.WHITE)
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, prefs.mmToPx(0.8f), 0, prefs.mmToPx(1.2f))
            }

            val trackFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(colWidthPx, barLengthPx)
            }

            val bgTrack = View(this).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#33FFFFFF"))
                    this.cornerRadius = cornerRadius
                }
                layoutParams = FrameLayout.LayoutParams(barWidthPx, barLengthPx).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            }

            val initialPct = getVolumePercent(stream)
            val fillHeight = ((barLengthPx * initialPct) / 100f).toInt().coerceIn(prefs.mmToPx(1.0f), barLengthPx)
            val fillView = View(this).apply {
                background = GradientDrawable().apply {
                    setColor(barColor)
                    this.cornerRadius = cornerRadius
                }
                layoutParams = FrameLayout.LayoutParams(barWidthPx, fillHeight).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                }
            }

            trackFrame.addView(bgTrack)
            trackFrame.addView(fillView)

            var lastY = 0f
            var acc = 0f
            trackFrame.setOnTouchListener { _, ev ->
                resetPanelAutoClose()
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastY = ev.rawY
                        acc = 0f
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = ev.rawY - lastY
                        lastY = ev.rawY
                        val maxV = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
                        val curV = audioManager.getStreamVolume(stream)
                        acc += (-dy / barLengthPx.toFloat()) * maxV.toFloat()
                        val steps = acc.toInt()
                        if (steps != 0) {
                            acc -= steps
                            val nextV = (curV + steps).coerceIn(0, maxV)
                            if (nextV != curV) {
                                audioManager.setStreamVolume(stream, nextV, 0)
                            }
                        }
                        val pct = getVolumePercent(stream)
                        pctLabel.text = "$pct%"
                        val lp = fillView.layoutParams as FrameLayout.LayoutParams
                        lp.height = ((barLengthPx * pct) / 100f).toInt().coerceIn(prefs.mmToPx(1.0f), barLengthPx)
                        fillView.layoutParams = lp
                    }
                }
                true
            }

            col.addView(icon)
            col.addView(pctLabel)
            col.addView(trackFrame)
            panel.addView(col)
        }

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val pParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or (if (prefs.isRightSide) Gravity.END else Gravity.START)
            x = prefs.mmToPx(6.5f)
            y = (mainParams?.y ?: (screenH * 0.25f).toInt()).coerceIn(0, (screenH - barLengthPx - prefs.mmToPx(12f)).coerceAtLeast(0))
        }

        panel.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                hideMultiChannelPanel()
            } else {
                resetPanelAutoClose()
            }
            false
        }

        panelContainer = panel
        panelParams = pParams
        isPanelOpen = true
        windowManager.addView(panel, pParams)
        resetPanelAutoClose()
    }
    private fun resetPanelAutoClose() {
        handler.removeCallbacks(closePanelRunnable)
        handler.postDelayed(closePanelRunnable, 2000L)
    }

    private fun hideMultiChannelPanel() {
        handler.removeCallbacks(closePanelRunnable)
        panelContainer?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        panelContainer = null
        panelParams = null
        isPanelOpen = false
        scheduleFadeOut()
    }

    private fun triggerHaptic(singlePulse: Boolean) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (singlePulse) {
                vibrator.vibrate(VibrationEffect.createOneShot(32L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 28L, 45L, 28L), -1))
            }
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(if (singlePulse) 32L else 85L)
        }
    }

    private class GestureIndicatorView(context: Context) : View(context) {
        enum class Mode { NONE, PERCENT, ARROW, REPOSITION }

        private var mode = Mode.NONE
        private var percent = 0
        private var progress = 0f
        private var baseColor = Color.WHITE
        private var isRightSide = true

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }

        private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#AA000000")
        }

        fun updateState(mode: Mode, percent: Int, progress: Float, baseColor: Int, isRightSide: Boolean) {
            this.mode = mode
            this.percent = percent
            this.progress = progress
            this.baseColor = baseColor
            this.isRightSide = isRightSide
            invalidate()
        }

        fun clear() {
            mode = Mode.NONE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (mode == Mode.NONE) return

            val w = width.toFloat()
            val h = height.toFloat()
            val edgePad = 2f

            when (mode) {
                Mode.NONE -> Unit
                Mode.PERCENT -> {
                    textPaint.textSize = (h * 0.56f).coerceIn(22f, 44f)
                    val label = "$percent%"
                    val textW = textPaint.measureText(label)
                    val x = if (isRightSide) (w - edgePad - textW).coerceAtLeast(0f) else edgePad
                    val y = h * 0.72f
                    canvas.drawText(label, x, y, textPaint)
                }

                Mode.ARROW -> {
                    val arrowW = (w * 0.62f).coerceAtLeast(24f)
                    val arrowH = (h * 0.56f).coerceAtLeast(20f)
                    val top = (h - arrowH) / 2f
                    val left = if (isRightSide) w - edgePad - arrowW else edgePad
                    val right = left + arrowW
                    val midY = top + arrowH / 2f

                    val path = Path()
                    if (isRightSide) {
                        path.moveTo(left, midY)
                        path.lineTo(left + arrowW * 0.48f, top)
                        path.lineTo(left + arrowW * 0.48f, top + arrowH * 0.28f)
                        path.lineTo(right, top + arrowH * 0.28f)
                        path.lineTo(right, top + arrowH * 0.72f)
                        path.lineTo(left + arrowW * 0.48f, top + arrowH * 0.72f)
                        path.lineTo(left + arrowW * 0.48f, top + arrowH)
                        path.close()
                    } else {
                        path.moveTo(right, midY)
                        path.lineTo(right - arrowW * 0.48f, top)
                        path.lineTo(right - arrowW * 0.48f, top + arrowH * 0.28f)
                        path.lineTo(left, top + arrowH * 0.28f)
                        path.lineTo(left, top + arrowH * 0.72f)
                        path.lineTo(right - arrowW * 0.48f, top + arrowH * 0.72f)
                        path.lineTo(right - arrowW * 0.48f, top + arrowH)
                        path.close()
                    }

                    shapePaint.color = Color.parseColor("#55000000")
                    canvas.drawPath(path, shapePaint)

                    canvas.save()
                    if (isRightSide) {
                        canvas.clipRect(right - arrowW * progress, top, right, top + arrowH)
                    } else {
                        canvas.clipRect(left, top, left + arrowW * progress, top + arrowH)
                    }
                    shapePaint.color = if (progress >= 0.75f) Color.parseColor("#FF3B30") else baseColor
                    canvas.drawPath(path, shapePaint)
                    canvas.restore()
                    canvas.drawPath(path, strokePaint)
                }

                Mode.REPOSITION -> {
                    val miniBarW = (w * 0.14f).coerceAtLeast(6f)
                    val miniBarH = (h * 0.56f).coerceAtLeast(18f)
                    val guideGap = (w * 0.14f).coerceAtLeast(6f)
                    val guideW = (w * 0.08f).coerceAtLeast(3f)
                    val guideH = (h * 0.76f).coerceAtLeast(24f)

                    shapePaint.color = baseColor
                    if (isRightSide) {
                        val barRight = w - edgePad
                        val barLeft = barRight - miniBarW
                        val barTop = (h - miniBarH) / 2f
                        val barRect = RectF(barLeft, barTop, barRight, barTop + miniBarH)
                        canvas.drawRoundRect(barRect, miniBarW / 2f, miniBarW / 2f, shapePaint)
                        canvas.drawRoundRect(barRect, miniBarW / 2f, miniBarW / 2f, strokePaint)

                        val guideRight = barLeft - guideGap
                        val guideLeft = guideRight - guideW
                        val guideTop = (h - guideH) / 2f
                        val guideRect = RectF(guideLeft, guideTop, guideRight, guideTop + guideH)
                        canvas.drawRoundRect(guideRect, guideW / 2f, guideW / 2f, shapePaint)
                    } else {
                        val barLeft = edgePad
                        val barRight = barLeft + miniBarW
                        val barTop = (h - miniBarH) / 2f
                        val barRect = RectF(barLeft, barTop, barRight, barTop + miniBarH)
                        canvas.drawRoundRect(barRect, miniBarW / 2f, miniBarW / 2f, shapePaint)
                        canvas.drawRoundRect(barRect, miniBarW / 2f, miniBarW / 2f, strokePaint)

                        val guideLeft = barRight + guideGap
                        val guideRight = guideLeft + guideW
                        val guideTop = (h - guideH) / 2f
                        val guideRect = RectF(guideLeft, guideTop, guideRight, guideTop + guideH)
                        canvas.drawRoundRect(guideRect, guideW / 2f, guideW / 2f, shapePaint)
                    }
                }
            }
        }
    }
}
