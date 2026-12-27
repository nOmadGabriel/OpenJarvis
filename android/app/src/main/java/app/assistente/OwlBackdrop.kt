package app.assistente

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** Cenário parado atrás das telas: noite, teia no canto e, no Início, a árvore, a estante e o balcão. */
class OwlBackdrop(private val ui: Ui) : Drawable() {
    private val art = Sketch.load(ui.context, "coruja.txt")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val sky = Paint()
    private val candle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 38f, 0x73FFC65C, 0x00FFC65C, Shader.TileMode.CLAMP)
    }

    /** Altura do centro do anel e do balcão. Sem isso, só a noite aparece. */
    private var center = 0f
    private var floor = 0f

    fun room(center: Float, floor: Float) {
        if (center == this.center && floor == this.floor) return
        this.center = center
        this.floor = floor
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        sky.shader = LinearGradient(
            0f, 0f, 0f, bounds.height() * 0.7f, 0xFF101D17.toInt(), 0xFF36573F.toInt(), Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        val wide = bounds.width().toFloat()
        val tall = bounds.height().toFloat()
        val unit = wide / 390
        canvas.drawRect(0f, 0f, wide, tall, sky)
        paint.style = Paint.Style.FILL
        STARS.forEachIndexed { i, (x, y) ->
            paint.color = OwlView.fade(ui.skin.text, 0.45f + i % 4 * 0.12f)
            canvas.drawCircle(x * unit, y * unit, (1 + i % 3 * 0.5f) * unit, paint)
        }
        if (floor > 0) room(canvas, unit, wide, tall)
        canvas.saveLayerAlpha(0f, 0f, 90 * unit, 90 * unit, 100)
        put(canvas, "teia-canto", 0f, 0f, unit)
        canvas.restore()
    }

    private fun room(canvas: Canvas, unit: Float, wide: Float, tall: Float) {
        canvas.save()
        canvas.clipRect(0f, 0f, wide, floor)
        // A árvore e a estante se apoiam no balcão; em telas compridas, o tronco segue até o alto.
        paint.style = Paint.Style.FILL
        paint.color = 0xFF4A3020.toInt()
        val base = maxOf(center, floor - 272 * unit)
        canvas.drawRect(0f, 0f, 34 * unit, base, paint)
        put(canvas, "arvore", 0f, base, unit)
        put(canvas, "estante", wide, base, unit)
        canvas.restore()
        for ((x, y, size) in CANDLES) {
            if (center + y * unit < 100 * unit) continue // Não passa por trás do título.
            canvas.save()
            canvas.translate(wide / 2 + x * unit, center + y * unit)
            canvas.scale(size * unit, size * unit)
            canvas.translate(0f, -12f)
            canvas.drawCircle(0f, 0f, 38f, candle)
            canvas.translate(0f, 12f)
            art.getValue("vela").draw(canvas, paint, ui.accent)
            canvas.restore()
        }
        paint.style = Paint.Style.FILL
        paint.color = ui.skin.background
        canvas.drawRect(0f, floor, wide, tall, paint)
        paint.color = 0xFF7A5232.toInt()
        canvas.drawRect(0f, floor, wide, floor + 16 * unit, paint)
        // Com letra grande, o texto ocupa a largura toda e os enfeites atrapalhariam a leitura.
        if (ui.context.resources.configuration.fontScale < 1.2f) {
            put(canvas, "cogumelos", 0f, floor, unit)
            put(canvas, "chapeu-vassoura", wide, floor, unit)
        }
    }

    private fun put(canvas: Canvas, name: String, x: Float, y: Float, scale: Float) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        art.getValue(name).draw(canvas, paint, ui.accent)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Exigido pela classe base")
    override fun getOpacity() = PixelFormat.OPAQUE

    private companion object {
        val STARS = listOf(
            20 to 40, 70 to 22, 128 to 58, 182 to 30, 238 to 64, 290 to 28, 338 to 60, 374 to 24, 52 to 96, 212 to 100,
            150 to 140, 330 to 190, 372 to 250, 60 to 300, 300 to 330,
        )
        val CANDLES = listOf(Triple(-103f, -148f, 0.42f), Triple(55f, -156f, 0.45f))
    }
}
