package app.assistente

/** Situação atual, mostrada na tela. Fica só na memória. */
data class Status(
    val stage: Stage = Stage.OFF,
    val heard: String? = null,
    val reply: String? = null,
    val answer: Research.Answer? = null,
    val heardMs: Long = 0,
    val replyMs: Long = 0,
    val transcription: String? = null,
    val music: String? = null,
    val error: String? = null,
) {
    enum class Stage { OFF, WAITING, LISTENING, SEARCHING, REPLYING }

    val running get() = stage != Stage.OFF
    val talking get() = running && stage != Stage.WAITING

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
