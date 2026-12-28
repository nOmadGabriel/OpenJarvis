package app.assistente

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable

/** Folha com uma fileira de argolas no alto. */
class Notepad(sheet: Drawable, private val color: Int, private val density: Float) : LayerDrawable(arrayOf(sheet)) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3 * density
        strokeCap = Paint.Cap.ROUND
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        paint.color = color
        val edge = bounds.left + 34 * density
        val room = bounds.right - 34 * density - edge
        val count = (room / (28 * density)).toInt()
        for (i in 0..count) {
            val x = edge + room * i / count
            val hole = bounds.top + 16 * density
            canvas.drawCircle(x, hole, 3.5f * density, paint)
            canvas.drawLine(x, hole, x, bounds.top + 4 * density, paint)
        }
    }
}
