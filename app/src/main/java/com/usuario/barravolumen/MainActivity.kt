package com.usuario.barravolumen

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var overlayStatusText: TextView
    private lateinit var batteryStatusText: TextView
    private lateinit var enableSwitch: SwitchCompat

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        setContentView(buildConfigScreen())
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
        if (prefs.isEnabled && Settings.canDrawOverlays(this)) {
            startOrUpdateOverlay()
        }
    }

    @SuppressLint("BatteryLife")
    private fun buildConfigScreen(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#111214"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 56, 44, 72)
        }

        val title = TextView(this).apply {
            text = "Barra Lateral de Volumen"
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        val subtitle = TextView(this).apply {
            text = "Configura tamaño, color, posición y permisos"
            setTextColor(Color.parseColor("#A0A4AB"))
            textSize = 13f
            setPadding(0, 6, 0, 28)
        }
        root.addView(title)
        root.addView(subtitle)

        enableSwitch = SwitchCompat(this).apply {
            isChecked = prefs.isEnabled
            setOnCheckedChangeListener { _, checked ->
                prefs.isEnabled = checked
                if (checked) {
                    if (Settings.canDrawOverlays(this@MainActivity)) {
                        startOrUpdateOverlay()
                    } else {
                        requestOverlayPermission()
                    }
                } else {
                    stopService(Intent(this@MainActivity, VolumeOverlayService::class.java))
                }
            }
        }
        root.addView(createRowCard("Activar barra flotante", "Muestra la barra lateral sobre tus apps", enableSwitch))

        overlayStatusText = TextView(this).apply {
            textSize = 12f
        }
        val overlayBtn = Button(this).apply {
            text = "Abrir permiso"
            setOnClickListener { requestOverlayPermission() }
        }
        root.addView(createActionCard("Permiso sobre otras aplicaciones", overlayStatusText, overlayBtn))

        batteryStatusText = TextView(this).apply {
            textSize = 12f
        }
        val batteryBtn = Button(this).apply {
            text = "Excluir"
            setOnClickListener {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }
            }
        }
        root.addView(createActionCard("Mantener activa sin cierre por batería", batteryStatusText, batteryBtn))

        root.addView(
            createSliderCard(
                label = "Ancho de la barra",
                initialValueText = String.format(Locale.US, "%.1f mm", prefs.widthMm),
                max = 90,
                progress = ((prefs.widthMm - 1.5f) * 10f).toInt(),
                onChange = { p, valueView ->
                    val mm = 1.5f + (p / 10f)
                    prefs.widthMm = mm
                    valueView.text = String.format(Locale.US, "%.1f mm", mm)
                    notifyOverlayChanged()
                }
            )
        )

        root.addView(
            createSliderCard(
                label = "Largo de la barra",
                initialValueText = String.format(Locale.US, "%.1f cm", prefs.lengthCm),
                max = 75,
                progress = ((prefs.lengthCm - 1.5f) * 10f).toInt(),
                onChange = { p, valueView ->
                    val cm = 1.5f + (p / 10f)
                    prefs.lengthCm = cm
                    valueView.text = String.format(Locale.US, "%.1f cm", cm)
                    notifyOverlayChanged()
                }
            )
        )

        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 14, 0, 0)
        }
        val colorOptions = listOf(
            Pair("WHITE", "Blanco"),
            Pair("RED", "Rojo"),
            Pair("BLUE", "Azul"),
            Pair("GREEN", "Verde")
        )
        val colorButtons = mutableMapOf<String, Button>()
        fun highlightSelectedColor() {
            for ((code, btn) in colorButtons) {
                val active = prefs.colorChoice == code
                btn.setBackgroundColor(if (active) Color.parseColor("#2E6BF6") else Color.parseColor("#2A2D34"))
                btn.setTextColor(Color.WHITE)
            }
        }
        for ((code, name) in colorOptions) {
            val btn = Button(this).apply {
                text = name
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(4, 0, 4, 0)
                }
                setOnClickListener {
                    prefs.colorChoice = code
                    highlightSelectedColor()
                    notifyOverlayChanged()
                }
            }
            colorButtons[code] = btn
            colorRow.addView(btn)
        }
        highlightSelectedColor()
        root.addView(createVerticalCard("Color de la barra", colorRow))

        val sideRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 14, 0, 0)
        }
        val leftBtn = Button(this).apply {
            text = "Izquierda"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, 6, 0)
            }
        }
        val rightBtn = Button(this).apply {
            text = "Derecha"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(6, 0, 0, 0)
            }
        }
        fun highlightSide() {
            leftBtn.setBackgroundColor(if (!prefs.isRightSide) Color.parseColor("#2E6BF6") else Color.parseColor("#2A2D34"))
            rightBtn.setBackgroundColor(if (prefs.isRightSide) Color.parseColor("#2E6BF6") else Color.parseColor("#2A2D34"))
            leftBtn.setTextColor(Color.WHITE)
            rightBtn.setTextColor(Color.WHITE)
        }
        leftBtn.setOnClickListener {
            prefs.isRightSide = false
            highlightSide()
            notifyOverlayChanged()
        }
        rightBtn.setOnClickListener {
            prefs.isRightSide = true
            highlightSide()
            notifyOverlayChanged()
        }
        highlightSide()
        sideRow.addView(leftBtn)
        sideRow.addView(rightBtn)
        root.addView(createVerticalCard("Borde lateral de pantalla", sideRow))

        root.addView(
            createSliderCard(
                label = "Visibilidad en reposo (tras 1 s)",
                initialValueText = "${(prefs.idleAlpha * 100).toInt()}%",
                max = 80,
                progress = ((prefs.idleAlpha - 0.10f) * 100f).toInt(),
                onChange = { p, valueView ->
                    val alpha = 0.10f + (p / 100f)
                    prefs.idleAlpha = alpha
                    valueView.text = "${(alpha * 100).toInt()}%"
                    notifyOverlayChanged()
                }
            )
        )

        root.addView(
            createSliderCard(
                label = "Calibración de medida real",
                initialValueText = "${(prefs.scaleFactor * 100).toInt()}%",
                max = 70,
                progress = ((prefs.scaleFactor - 0.70f) * 100f).toInt(),
                onChange = { p, valueView ->
                    val factor = 0.70f + (p / 100f)
                    prefs.scaleFactor = factor
                    valueView.text = "${(factor * 100).toInt()}%"
                    notifyOverlayChanged()
                }
            )
        )

        scroll.addView(root)
        return scroll
    }

    private fun createCardBase(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1C1E22"))
            setPadding(32, 26, 32, 26)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, 20)
            }
        }
    }

    private fun createRowCard(title: String, desc: String, rightControl: View): View {
        val card = createCardBase().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        })
        textCol.addView(TextView(this).apply {
            text = desc
            setTextColor(Color.parseColor("#A0A4AB"))
            textSize = 12f
        })
        card.addView(textCol)
        card.addView(rightControl)
        return card
    }

    private fun createActionCard(title: String, statusView: TextView, actionBtn: Button): View {
        val card = createCardBase().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        })
        textCol.addView(statusView)
        card.addView(textCol)
        card.addView(actionBtn)
        return card
    }

    private fun createVerticalCard(title: String, content: View): View {
        val card = createCardBase()
        card.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(content)
        return card
    }

    private fun createSliderCard(
        label: String,
        initialValueText: String,
        max: Int,
        progress: Int,
        onChange: (Int, TextView) -> Unit
    ): View {
        val card = createCardBase()
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val titleView = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valueView = TextView(this).apply {
            text = initialValueText
            setTextColor(Color.parseColor("#6EA8FE"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }
        topRow.addView(titleView)
        topRow.addView(valueView)

        val seekBar = SeekBar(this).apply {
            this.max = max
            this.progress = progress.coerceIn(0, max)
            setPadding(0, 18, 0, 4)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(p, valueView)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }

        card.addView(topRow)
        card.addView(seekBar)
        return card
    }

    private fun refreshStatuses() {
        val canOverlay = Settings.canDrawOverlays(this)
        overlayStatusText.text = if (canOverlay) "Concedido" else "Pendiente (necesario para flotar)"
        overlayStatusText.setTextColor(if (canOverlay) Color.parseColor("#34C759") else Color.parseColor("#FF9F0A"))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        batteryStatusText.text = if (ignoring) "Excluida (protegida)" else "Optimización activa (puede cerrarse)"
        batteryStatusText.setTextColor(if (ignoring) Color.parseColor("#34C759") else Color.parseColor("#FF9F0A"))
    }

    private fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun startOrUpdateOverlay() {
        val intent = Intent(this, VolumeOverlayService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun notifyOverlayChanged() {
        if (prefs.isEnabled && Settings.canDrawOverlays(this)) {
            val intent = Intent(this, VolumeOverlayService::class.java).apply {
                action = VolumeOverlayService.ACTION_REFRESH
            }
            startService(intent)
        }
    }
}

