package app.assistente

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** A faixa que aparece por cima dos outros apps enquanto ele ouve. */
@SuppressLint("ViewConstructor")
class StripView(ui: Ui) : FrameLayout(ui.context) {
    private val wave = Wave(ui)
    private val label = ui.centered("", 20f, 800).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    init {
        val card = ui.column(10).apply {
            background = ui.shape(ui.skin.card, 28).apply { setStroke(ui.dp(2), ui.accent) }
            elevation = ui.dp(8).toFloat()
            setPadding(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(16))
            addView(wave, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(36)))
            addView(label, ui.wide())
        }
        val side = ui.dp(16)
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(side, side, side, side) })
        setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, 0, 0, insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom)
            insets
        }
        refresh()
    }

    fun refresh() {
        val hearing = Status.current.stage == Status.Stage.LISTENING
        val text = tail(Status.words).ifEmpty { if (Status.ready) "Pode falar" else if (hearing) "Um instante" else "" }
        if (text.isNotEmpty() && label.text.toString() != text) label.text = text
        wave.step(Status.ready, if (Status.ready) Status.voice else 0f)
    }

    /** Barras que acompanham o volume da fala; apagadas até o microfone ficar pronto. */
    private class Wave(private val ui: Ui) : View(ui.context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private var level = 0f
        private var ready = false
        private var time = 0f

        fun step(ready: Boolean, voice: Float) {
            this.ready = ready
            level += (voice - level) * if (voice > level) 0.6f else 0.2f
            time += 0.35f
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            paint.color = if (ready) ui.accent else ui.skin.soft
            paint.alpha = if (ready) 255 else 110
            val gap = width / BARS.toFloat()
            paint.strokeWidth = gap * 0.42f
            val tallest = height / 2f - paint.strokeWidth / 2
            for (i in 0 until BARS) {
                val middle = 1 - abs(i - (BARS - 1) / 2f) / (BARS / 2f)
                val sway = 0.5f + 0.5f * sin(time + i * 2 * PI / 7).toFloat()
                val tall = tallest * if (ready) (0.08f + (0.12f + level * 0.88f) * middle * sway).coerceAtMost(1f) else 0.04f
                val x = gap * (i + 0.5f)
                canvas.drawLine(x, height / 2f - tall, x, height / 2f + tall, paint)
            }
        }
    }

    companion object {
        private const val BARS = 27
        private const val LONG = 48

        /** O fim da frase é o que interessa: mostra as últimas palavras. */
        fun tail(text: String): String {
            if (text.length <= LONG) return text
            return "…" + text.takeLast(LONG).substringAfter(' ')
        }
    }
}
