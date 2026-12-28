package app.assistente

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.time.LocalTime

/** O consultório: papel de parede bege, lambri marrom e, no Início, quadros, relógio, estante e planta. */
class ClinicBackdrop(ui: Ui) : Backdrop(ui) {
    private var minute = -1

    /** O relógio da parede mostra a hora certa. */
    override fun refresh() {
        if (minute >= 0 && minute != LocalTime.now().minute) invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val wide = bounds.width().toFloat()
        val tall = bounds.height().toFloat()
        val unit = wide / 390
        paint.style = Paint.Style.FILL
        box(canvas, 0f, 0f, wide, tall, ui.skin.background)
        for (i in 0..6) box(canvas, (17 + 56 * i) * unit, 0f, (39 + 56 * i) * unit, tall, 0xFFE3CFAE.toInt())
        panel(canvas, if (center > 0) center - 56 * scene else tall * 0.77f, wide, tall, unit)
        if (center == 0f) return
        ground(canvas, wide, tall, unit)
        if (floor > 0) furniture(canvas, wide, unit)
    }

    private fun panel(canvas: Canvas, top: Float, wide: Float, tall: Float, unit: Float) {
        box(canvas, 0f, top, wide, tall, 0xFFA97850.toInt())
        for (i in 0..10) box(canvas, (18.5f + 35 * i) * unit, top, (21.5f + 35 * i) * unit, tall, 0xFF946540.toInt())
        box(canvas, 0f, top, wide, top + 12 * unit, 0xFF7D4B2C.toInt())
        box(canvas, 0f, top, wide, top + 4 * unit, 0xFFC99A6F.toInt())
    }

    private fun ground(canvas: Canvas, wide: Float, tall: Float, unit: Float) {
        val top = center + 104 * scene
        box(canvas, 0f, top, wide, tall, 0xFFF6E9D6.toInt())
        val gap = 70 * unit
        var y = top + 40 * unit
        var row = 0
        while (y < tall) {
            box(canvas, 0f, y, wide, y + 2 * unit, PLANK)
            for (x in if (row % 2 == 0) intArrayOf(150, 330) else intArrayOf(60, 260)) {
                box(canvas, x * unit, y, (x + 2) * unit, y + gap, PLANK)
            }
            y += gap
            row++
        }
        box(canvas, 0f, top - 6 * unit, wide, top + 7 * unit, ui.skin.card)
        val rug = center + 136 * scene
        paint.color = 0xFFEF8A5F.toInt()
        canvas.drawOval(wide / 2 - 182 * unit, rug - 34 * scene, wide / 2 + 182 * unit, rug + 34 * scene, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4 * unit
        paint.color = 0xFFFFE0B8.toInt()
        // Costura: um tracinho a cada seis graus.
        for (i in 0 until 60) {
            canvas.drawArc(
                wide / 2 - 164 * unit, rug - 27 * scene, wide / 2 + 164 * unit, rug + 27 * scene, i * 6f, 3f, false, paint,
            )
        }
        paint.style = Paint.Style.FILL
    }

    private fun furniture(canvas: Canvas, wide: Float, unit: Float) {
        put(canvas, "estante", wide, center, unit)
        put(canvas, "planta", 0f, center, unit)
        // Com a cena no alto, os quadros passariam por trás do título.
        if (center - 200 * unit > 72 * unit) {
            put(canvas, "mancha", 56 * unit, center - 164 * unit, unit, -3f)
            put(canvas, "diploma", wide - 58 * unit, center - 160 * unit, unit, 2f)
            clock(canvas, wide / 2, center - 172 * unit, unit)
        } else {
            minute = -1
        }
        // Com letra grande, o texto ocupa a largura toda e os enfeites atrapalhariam a leitura.
        if (ui.context.resources.configuration.fontScale >= 1.2f) return
        put(canvas, "lencos", 40 * unit, floor - 16 * unit, unit)
        put(canvas, "caneca", wide - 44 * unit, floor - 17 * unit, unit)
    }

    private fun clock(canvas: Canvas, x: Float, y: Float, unit: Float) {
        put(canvas, "relogio", x, y, unit)
        val now = LocalTime.now()
        minute = now.minute
        paint.color = BrainView.INK
        paint.strokeWidth = 2.5f * unit
        hand(canvas, x, y, (now.hour % 12 + now.minute / 60f) * 30, 7 * unit)
        hand(canvas, x, y, now.minute * 6f, 11 * unit)
    }

    private fun hand(canvas: Canvas, x: Float, y: Float, turn: Float, length: Float) {
        canvas.save()
        canvas.rotate(turn, x, y)
        canvas.drawLine(x, y, x, y - length, paint)
        canvas.restore()
    }

    private fun box(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        paint.color = color
        canvas.drawRect(left, top, right, bottom, paint)
    }

    private companion object {
        val PLANK = Color.rgb(0xDF, 0xC7, 0xA5)
    }
}
