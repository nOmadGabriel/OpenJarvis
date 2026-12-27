package app.assistente

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** A coruja acordada, pequena, para escolher o tema. */
class OwlPortrait(private val ui: Ui) : Drawable() {
    private val art = Sketch.load(ui.context, "coruja.txt")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    override fun draw(canvas: Canvas) {
        val scale = bounds.height() / 116f
        canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        canvas.scale(scale, scale)
        for (part in listOf("cauda", "corpo", "asa-esquerda", "asa-direita", "cabeca")) {
            art.getValue(part).draw(canvas, paint, ui.accent)
        }
        paint.style = Paint.Style.FILL
        for (x in floatArrayOf(-14f, 14f)) {
            paint.color = 0xFFF0A92E.toInt()
            canvas.drawCircle(x, -24f, 11f, paint)
            paint.color = 0xFF1B1512.toInt()
            canvas.drawCircle(x, -24f, 6f, paint)
        }
        art.getValue("bico").draw(canvas, paint, ui.accent)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Exigido pela classe base")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
