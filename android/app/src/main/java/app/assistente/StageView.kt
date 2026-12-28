package app.assistente

import android.content.Context
import android.view.View

/** O centro da tela: o anel luminoso ou um personagem, mostrando o que o assistente está fazendo. */
abstract class StageView(context: Context) : View(context) {
    abstract fun show(status: Status)

    /** Ainda há uma animação que vale a pena ver até o fim. */
    open val busy get() = false

    /** Quanto da resposta já pode aparecer, de 0 a 1. */
    open val reveal get() = 1f

    /** Chamado quando [reveal] muda. */
    var onReveal: () -> Unit = {}

    companion object {
        fun create(ui: Ui): StageView =
            when (ui.skin) {
                Skin.FUTURIST -> RingView(ui.context, ui.accent, R.drawable.ic_mic)
                Skin.OWL -> OwlView(ui)
                Skin.CLINIC -> BrainView(ui)
            }
    }
}
