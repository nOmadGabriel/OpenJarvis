package app.assistente

/** Situação atual, mostrada na tela. Fica só na memória. */
data class Status(
    val stage: Stage = Stage.OFF,
    val heard: String? = null,
    val reply: String? = null,
    val heardMs: Long = 0,
    val replyMs: Long = 0,
    val transcription: String? = null,
    val music: String? = null,
    val error: String? = null,
) {
    enum class Stage { OFF, WAITING, LISTENING, REPLYING }

    val running get() = stage != Stage.OFF

    companion object {
        @Volatile
        var current = Status()
            private set

        @Synchronized
        fun update(change: Status.() -> Status) {
            current = current.change()
        }
    }
}
