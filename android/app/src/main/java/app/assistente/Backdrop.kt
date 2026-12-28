package app.assistente

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Cenário parado atrás das telas. */
abstract class Backdrop(protected val ui: Ui) : Drawable() {
    protected val art = Sketch.load(ui.context, ui.skin.drawings!!)
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** Altura do centro do anel, tamanho da cena e altura do cartão. Zero no que a tela não tem. */
    protected var center = 0f
        private set
    protected var scene = 0f
        private set
    protected var floor = 0f
        private set

    fun room(center: Float, scene: Float, floor: Float) {
        if (center == this.center && scene == this.scene && floor == this.floor) return
        this.center = center
        this.scene = scene
        this.floor = floor
        invalidateSelf()
    }

    /** Chamado de tempos em tempos com a tela aberta. */
    open fun refresh() = Unit

    protected fun put(canvas: Canvas, name: String, x: Float, y: Float, scale: Float, turn: Float = 0f) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(turn)
        canvas.scale(scale, scale)
        art.getValue(name).draw(canvas, paint, ui.accent)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Exigido pela classe base")
    override fun getOpacity() = PixelFormat.OPAQUE

    companion object {
        /** Nulo no tema futurista, que tem fundo liso. */
        fun create(ui: Ui): Backdrop? = when (ui.skin) {
            Skin.FUTURIST -> null
            Skin.OWL -> OwlBackdrop(ui)
            Skin.CLINIC -> ClinicBackdrop(ui)
        }
    }
}
