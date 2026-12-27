package app.assistente

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Anel luminoso: arcos que giram e, durante a conversa, ondas de voz no centro. */
class RingView(context: Context, private val accent: Int, icon: Int) : StageView(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon: Drawable = context.getDrawable(icon)!!.mutate().apply { setTint(accent) }

    override fun show(status: Status) {
        alpha = if (status.running) 1f else 0.4f
        talking = status.talking
    }

    private var talking = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        if (w == 0 || h == 0) return
        glow.shader = RadialGradient(
            w / 2f, h / 2f, min(w, h) / 2f,
            intArrayOf(alpha(0.34f), alpha(0.2f), alpha(0f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val unit = min(width, height) / 310f
        val x = width / 2f
        val y = height / 2f
        val moving = ValueAnimator.areAnimatorsEnabled()
        val seconds = if (moving) SystemClock.uptimeMillis() / 1000f else 0f

        canvas.drawCircle(x, y, 155 * unit, glow)
        circle(canvas, x, y, 98 * unit, 22 * unit, alpha(0.16f))
        circle(canvas, x, y, 98 * unit, 9 * unit, accent)
        circle(canvas, x, y, 98 * unit, 2.5f * unit, Color.argb(217, 255, 255, 255))
        arcs(canvas, x, y, 120 * unit, 5 * unit, seconds * 15 % 360, 3, 70f, 0.7f)
        arcs(canvas, x, y, 137 * unit, 2.5f * unit, -(seconds * 22) % 360, 3, 30f, 0.6f)

        if (talking) {
            stroke.color = accent
            stroke.strokeWidth = 11 * unit
            BARS.forEachIndexed { i, half ->
                val wave = 0.7f + 0.3f * sin(seconds * 2 * PI.toFloat() * 1.1f + i * 2.1f)
                val bar = half * wave * unit
                val at = x + (i - 2) * 22 * unit
                canvas.drawLine(at, y - bar, at, y + bar, stroke)
            }
        } else {
            val half = (48 * unit).toInt()
            icon.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
            icon.draw(canvas)
        }
        if (moving && alpha > 0.5f) postInvalidateDelayed(if (talking) 16 else 33)
    }

    private fun circle(canvas: Canvas, x: Float, y: Float, radius: Float, width: Float, color: Int) {
        stroke.strokeWidth = width
        stroke.color = color
        canvas.drawCircle(x, y, radius, stroke)
    }

    private fun arcs(
        canvas: Canvas, x: Float, y: Float, radius: Float, width: Float,
        start: Float, count: Int, sweep: Float, strength: Float,
    ) {
        stroke.strokeWidth = width
        stroke.color = alpha(strength)
        repeat(count) { i ->
            canvas.drawArc(
                x - radius, y - radius, x + radius, y + radius, start + i * 360f / count, sweep, false, stroke,
            )
        }
    }

    private fun alpha(value: Float) =
        Color.argb((value * 255).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent))

    private companion object {
        val BARS = floatArrayOf(18f, 35f, 49f, 35f, 18f)
    }
}
