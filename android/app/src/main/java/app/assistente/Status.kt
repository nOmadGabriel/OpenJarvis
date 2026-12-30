package app.assistente

/** Situação atual, mostrada na tela. Fica só na memória. */
data class Status(
    val stage: Stage = Stage.OFF,
    val heard: String? = null,
    val reply: String? = null,
    val answer: Research.Answer? = null,
    val heardMs: Long = 0,
    val replyMs: Long = 0,
    /** Espera do reconhecedor depois da última palavra. */
    val silenceMs: Long = 0,
    val transcription: String? = null,
    val listening: String? = null,
    val music: String? = null,
    val error: String? = null,
    val scene: Scene = Scene.TALK,
    /** Muda a cada fala, para a mesma cena poder recomeçar. */
    val sceneId: Int = 0,
    val board: List<String> = emptyList(),
) {
    enum class Stage { OFF, WAITING, LISTENING, SEARCHING, REPLYING }

    /** O que mostrar enquanto responde: só falar, preparar a resposta no caldeirão ou anotar no quadro. */
    enum class Scene { TALK, CAULDRON, BOARD }

    val running get() = stage != Stage.OFF
    val talking get() = running && stage != Stage.WAITING

    companion object {
        @Volatile
        var current = Status()
            private set

        /** Volume da fala que está sendo ouvida, de 0 a 1. */
        @Volatile
        var voice = 0f

        /** O microfone está aberto: a pessoa já pode falar. */
        @Volatile
        var ready = false

        /** As palavras entendidas até agora nesta escuta. */
        @Volatile
        var words = ""

        /** A tela Início está à vista e já mostra que ele ouve. */
        @Volatile
        var home = false

        @Synchronized
        fun update(change: Status.() -> Status) {
            current = current.change()
        }
    }
}
