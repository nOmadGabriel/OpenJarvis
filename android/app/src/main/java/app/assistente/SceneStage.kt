package app.assistente

/** Decide qual cena a coruja está fazendo e até quando ela precisa terminar. Tempos em segundos. */
class SceneStage {
    enum class Act { SLEEP, LISTEN, TALK, BOARD, BOOKS, CAULDRON }

    var act = Act.SLEEP
        private set
    var since = 0f
        private set

    /** Respostas longas levam três ingredientes; as curtas, um só. A voz não espera por eles. */
    var full = false
        private set
    private var sceneId = -1

    val boom get() = if (full) FULL_BOOM else SHORT_BOOM
    val throws get() = if (full) listOf(0.35f, 0.6f, 0.85f) else listOf(0.2f)

    /** Verdadeiro enquanto o quadro ou a fumaça ainda não terminou, mesmo que a fala já tenha acabado. */
    fun busy(now: Float) = when (act) {
        Act.BOARD -> now - since < BOARD_SECONDS
        Act.CAULDRON -> now - since < boom + SMOKE_SECONDS
        else -> false
    }

    /** Devolve verdadeiro se uma cena nova começou. */
    fun show(status: Status, now: Float): Boolean {
        val next = when (status.stage) {
            Status.Stage.OFF, Status.Stage.WAITING -> Act.SLEEP
            Status.Stage.LISTENING -> Act.LISTEN
            Status.Stage.SEARCHING -> Act.BOOKS
            Status.Stage.REPLYING -> when (status.scene) {
                Status.Scene.TALK -> Act.TALK
                Status.Scene.CAULDRON -> Act.CAULDRON
                Status.Scene.BOARD -> Act.BOARD
            }
        }
        val again = next == act && status.sceneId != sceneId && (next == Act.CAULDRON || next == Act.BOARD)
        if (next == act && !again) return false
        if (next == Act.SLEEP && status.stage == Status.Stage.WAITING && busy(now)) return false
        act = next
        since = now
        sceneId = status.sceneId
        if (next == Act.CAULDRON) full = status.answer != null
        return true
    }

    companion object {
        const val SHORT_BOOM = 0.7f
        const val FULL_BOOM = 1.35f
        const val SMOKE_SECONDS = 2.4f
        const val BOARD_SECONDS = 6.8f
        const val WRITE_FROM = 0.9f
        const val WRITE_LINE = 1f
        const val TICK_AT = 4f
        const val PERCH_AT = 4.7f
    }
}
