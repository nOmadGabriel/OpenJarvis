package app.assistente

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.sin

/** Fumaça que sai do caldeirão, cobre o pergaminho e se abre mostrando a resposta. Não recebe toques. */
@SuppressLint("ViewConstructor")
class SmokeView(private val owl: OwlView, private val target: () -> View) : View(owl.context) {
    private val puffs = COLORS.toList().map { color ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                0f, 0f, 1f, intArrayOf(color, OwlView.fade(color, 0.75f), OwlView.fade(color, 0f)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        }
    }
    private val here = IntArray(2)
    private val there = IntArray(2)

    init {
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        owl.smoke = this
    }

    override fun onDraw(canvas: Canvas) {
        val age = owl.smokeAge ?: return
        val unit = width / 390f
        val paper = target()
        getLocationInWindow(here)
        owl.getLocationInWindow(there)
        val fromX = there[0] - here[0] + owl.width / 2f + owl.width * 0.2f
        val fromY = there[1] - here[1] + owl.height * 0.58f
        paper.getLocationInWindow(there)
        val left = (there[0] - here[0]).toFloat()
        val top = (there[1] - here[1]).toFloat()
        repeat(18) { i ->
            val p = (age - 0.1f - i % 6 * 0.05f) / 2f
            if (p <= 0 || p >= 1) return@repeat
            val spread = OwlView.ease(p * 2.6f)
            val toX = left + paper.width * (0.04f + i * 137 % 302 / 330f)
            val toY = top + paper.height * (0.08f + i * 67 % 118 / 135f)
            val paint = puffs[i % 3]
            paint.alpha = (235 * (1 - OwlView.ease((p - 0.4f) * 1.8f))).toInt()
            val radius = (18 + (46 + i % 4 * 9) * spread) * unit
            canvas.save()
            canvas.translate(fromX + (toX - fromX) * spread + 6 * unit * sin(age * 2 + i), fromY + (toY - fromY) * spread - 14 * unit * p)
            canvas.scale(radius, radius)
            canvas.drawCircle(0f, 0f, 1f, paint)
            canvas.restore()
        }
    }

    companion object {
        val COLORS = intArrayOf(0xFFE9F7CF.toInt(), 0xFFCFEAA0.toInt(), 0xFFF7FFE6.toInt())
    }
}
