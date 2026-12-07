package com.claudy.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The glowing orb that shows what Claude is doing. */
class OrbView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t0 = System.nanoTime()
    private var r = 0f

    private fun colorFor(s: String) = when (s) {
        "listening" -> Color.parseColor("#F0A07F")
        "thinking" -> Color.parseColor("#E8B86A")
        "paused" -> Color.parseColor("#5F5B55")
        "muted", "off" -> Color.parseColor("#4A4743")
        "loading" -> Color.parseColor("#7A756D")
        "error" -> Color.parseColor("#C0504D")
        else -> Color.parseColor("#D97757")
    }

    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    private fun lighten(c: Int, f: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt()
    )

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val t = (System.nanoTime() - t0) / 1e9f
        val s = AssistantService.state
        val lvl = AssistantService.level
        val cx = width / 2f
        val cy = height / 2f
        val base = min(width, height) / 2f * 0.45f
        val target = base * when (s) {
            "listening" -> 1.05f + lvl * 0.45f + 0.03f * sin(t * 6)
            "speaking" -> 1f + 0.18f * abs(sin(t * 9)) * abs(sin(t * 2.3f + 1))
            "idle" -> 0.92f + 0.04f * sin(t * 1.6f) + lvl * 0.12f
            "thinking" -> 0.95f + 0.03f * sin(t * 4)
            "loading" -> 0.85f + 0.07f * sin(t * 3)
            else -> 0.82f
        }
        if (r == 0f) r = target
        r += (target - r) * 0.25f
        val color = colorFor(s)

        // glow
        paint.shader = RadialGradient(cx, cy, r * 1.9f, intArrayOf(alpha(color, 110), alpha(color, 0)),
            floatArrayOf(0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r * 1.9f, paint)
        // body with a soft highlight
        paint.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.35f, r * 1.5f,
            intArrayOf(lighten(color, 0.3f), color), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, paint)
        paint.shader = null

        if (s == "thinking") {
            paint.color = Color.parseColor("#F3D39B")
            for (k in 0 until 3) {
                val a = t * 3 + k * 2.094f
                c.drawCircle(cx + cos(a) * (r + base * 0.35f), cy + sin(a) * (r + base * 0.35f), base * 0.07f, paint)
            }
        }
        if (s == "muted") {
            paint.color = Color.parseColor("#1B1A18")
            paint.strokeWidth = base * 0.1f
            paint.strokeCap = Paint.Cap.ROUND
            c.drawLine(cx - r * 0.5f, cy + r * 0.5f, cx + r * 0.5f, cy - r * 0.5f, paint)
        }
        postInvalidateOnAnimation()
    }
}
