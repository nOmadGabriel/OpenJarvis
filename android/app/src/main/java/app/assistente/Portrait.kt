package app.assistente

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** O personagem acordado, pequeno, para escolher o tema. */
class Portrait(private val ui: Ui) : Drawable() {
    private val art = Sketch.load(ui.context, ui.skin.drawings!!)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    override fun draw(canvas: Canvas) {
        val owl = ui.skin == Skin.OWL
        val scale = bounds.height() / 116f
        canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY() + if (owl) 0f else 12 * scale)
        canvas.scale(scale, scale)
        val parts = if (owl) listOf("cauda", "corpo", "asa-esquerda", "asa-direita", "cabeca") else listOf("cerebro")
        parts.forEach { art.getValue(it).draw(canvas, paint, ui.accent) }
        val level = if (owl) -24f else -12f
        paint.style = Paint.Style.FILL
        for (x in floatArrayOf(-14f, 14f)) {
            paint.color = if (owl) 0xFFF0A92E.toInt() else Color.WHITE
            canvas.drawCircle(x, level, 11f, paint)
            paint.color = if (owl) 0xFF1B1512.toInt() else BrainView.INK
            canvas.drawCircle(x, level, 6f, paint)
        }
        if (owl) {
            art.getValue("bico").draw(canvas, paint, ui.accent)
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            canvas.drawArc(-7f, 1f, 7f, 9f, 0f, 180f, false, paint)
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Exigido pela classe base")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
