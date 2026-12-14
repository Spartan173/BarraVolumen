package com.usuario.barravolumen

import android.content.Context
import android.graphics.Color
import android.util.TypedValue

class PrefsManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("barra_volumen_prefs", Context.MODE_PRIVATE)

    var isEnabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    var widthMm: Float
        get() = prefs.getFloat("width_mm", 3.0f)
        set(value) = prefs.edit().putFloat("width_mm", value.coerceIn(1.5f, 12.0f)).apply()

    var lengthCm: Float
        get() = prefs.getFloat("length_cm", 3.0f)
        set(value) = prefs.edit().putFloat("length_cm", value.coerceIn(1.5f, 10.0f)).apply()

    var colorChoice: String
        get() = prefs.getString("color_choice", "WHITE") ?: "WHITE"
        set(value) = prefs.edit().putString("color_choice", value).apply()

    var isRightSide: Boolean
        get() = prefs.getBoolean("is_right_side", true)
        set(value) = prefs.edit().putBoolean("is_right_side", value).apply()

    var verticalFraction: Float
        get() = prefs.getFloat("vertical_fraction", 0.28f)
        set(value) = prefs.edit().putFloat("vertical_fraction", value.coerceIn(0.05f, 0.90f)).apply()

    var idleAlpha: Float
        get() = prefs.getFloat("idle_alpha", 0.35f)
        set(value) = prefs.edit().putFloat("idle_alpha", value.coerceIn(0.10f, 0.95f)).apply()

    var scaleFactor: Float
        get() = prefs.getFloat("scale_factor", 1.0f)
        set(value) = prefs.edit().putFloat("scale_factor", value.coerceIn(0.70f, 1.40f)).apply()

    fun mmToPx(mm: Float): Int {
        val raw = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_MM,
            mm * scaleFactor,
            context.resources.displayMetrics
        )
        return raw.toInt().coerceAtLeast(4)
    }

    fun cmToPx(cm: Float): Int = mmToPx(cm * 10f)

    fun getBarColorInt(): Int {
        return when (colorChoice) {
            "RED" -> Color.parseColor("#FF3B30")
            "BLUE" -> Color.parseColor("#007AFF")
            "GREEN" -> Color.parseColor("#34C759")
            else -> Color.parseColor("#FFFFFF")
        }
    }
}
