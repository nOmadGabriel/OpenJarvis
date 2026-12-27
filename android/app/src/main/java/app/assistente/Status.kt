package app.assistente

/** Situação atual, mostrada na tela. Fica só na memória. */
data class Status(
    val running: Boolean = false,
    val phase: String = "Desligado",
    val heard: String? = null,
    val reply: String? = null,
    val heardMs: Long = 0,
    val replyMs: Long = 0,
    val transcription: String? = null,
    val music: String? = null,
    val error: String? = null,
) {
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
