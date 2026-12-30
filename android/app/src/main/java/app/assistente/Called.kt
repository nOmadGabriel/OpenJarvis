package app.assistente

/** A pessoa pode chamar o assistente de novo enquanto ele já ouve. O nome não faz parte do pedido. */
object Called {
    private val word = Regex("[a-z0-9]+")
    private val greetings = setOf("hey", "ei", "oi", "ola", "o", "ok", "alo", "e", "ai")

    /** Depois do nome, estas palavras mostram que ele é o assunto: "Drácula de Bram Stoker". */
    private val about = setOf("de", "do", "da", "dos", "das", "e", "foi", "era", "tem", "sao")

    /** O pedido sem o nome chamado no começo ou no fim. Vazio se foi só o nome. */
    fun strip(spoken: String, name: String): String {
        val folded = AppointmentParser.fold(spoken)
        val said = word.findAll(folded).toList()
        val names = listOf(name, "jarvis").map { one -> word.findAll(AppointmentParser.fold(one)).map { it.value }.toList() }.filter { it.isNotEmpty() }
        fun called(at: Int): Int = names.firstOrNull { one -> one.indices.all { said.getOrNull(at + it)?.value == one[it] } }?.size ?: 0
        var at = 0
        while (at < said.size) {
            val skip = if (said[at].value in greetings && called(at) == 0) 1 else 0
            val size = called(at + skip)
            if (size == 0) break
            at += skip + size
        }
        if (at == said.size) return if (at == 0) spoken else ""
        if (at > 0) return if (said[at].value in about) spoken else spoken.substring(said[at].range.first)
        // No fim, só quando o resto já é um comando inteiro: "me fale sobre Drácula" precisa do nome.
        for (one in names) {
            val from = said.size - one.size
            if (from <= 0 || called(from) != one.size) continue
            val rest = spoken.substring(0, said[from].range.first).trim(' ', ',')
            if (CommandParser.complete(rest)) return rest
        }
        return spoken
    }
}
