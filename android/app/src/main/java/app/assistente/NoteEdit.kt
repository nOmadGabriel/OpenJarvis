package app.assistente

/** Acha e tira um pedaço de uma nota pelo que a pessoa disse. */
object NoteEdit {
    /**
     * Um pedaço da linha [line]. [part] é o trecho entre vírgulas ou "e" onde está o que foi dito, em [exact].
     * Quando os dois são iguais, não há dúvida do que apagar.
     */
    data class Spot(val note: Note, val line: Int, val part: IntRange, val exact: IntRange) {
        private val text get() = note.body.lines()[line]
        val sure get() = part == exact
        val partText get() = text.substring(part).trim().trimEnd('.')
        val exactText get() = text.substring(exact).trim()
    }

    private val word = Regex("[a-z0-9]+")
    private val separator = Regex(" *[,;] *(?:e +)?| +e +")
    private val small = setOf("o", "a", "os", "as", "de", "do", "da", "dos", "das", "um", "uma", "e", "que", "com", "no", "na", "para", "pra", "sobre")

    /** A fala nem sempre vem igual ao que está escrito: aceita singular e plural e uma letra trocada em palavra comprida. */
    fun same(one: String, other: String): Boolean {
        if (one == other) return true
        if (one.any(Char::isDigit) || other.any(Char::isDigit)) return false
        if (minOf(one.length, other.length) >= 3 && (one + "s" == other || other + "s" == one)) return true
        return minOf(one.length, other.length) >= 5 && close(one, other)
    }

    /** Uma letra a mais, a menos ou trocada. */
    private fun close(one: String, other: String): Boolean {
        if (one.length > other.length) return close(other, one)
        if (other.length - one.length > 1) return false
        val i = one.indices.firstOrNull { one[it] != other[it] } ?: return true
        return one.substring(if (one.length == other.length) i + 1 else i) == other.substring(i + 1)
    }

    fun find(note: Note, said: String): List<Spot> {
        val asked = word.findAll(AppointmentParser.fold(said)).map { it.value }.toList().let { all -> all.filter { it !in small }.ifEmpty { all } }
        if (asked.isEmpty()) return emptyList()
        val found = note.body.lines().flatMapIndexed { i, line -> spots(note, i, line, asked) }
        // Uma linha que é só o que foi dito ganha de outra que apenas o contém; repetidas, vale a última.
        val best = found.filter { it.sure }.ifEmpty { found }
        return best.asReversed().distinctBy { it.partText.lowercase() to it.exactText.lowercase() }.asReversed()
    }

    private fun spots(note: Note, index: Int, line: String, asked: List<String>): List<Spot> {
        val folded = AppointmentParser.fold(line)
        val words = word.findAll(folded).filter { it.value !in small || it.value in asked }.toList()
        val parts = parts(folded)
        return (0..words.size - asked.size).filter { at -> asked.indices.all { same(words[at + it].value, asked[it]) } }.map { at ->
            val exact = words[at].range.first..words[at + asked.size - 1].range.last
            // O que foi dito pode passar por mais de um trecho, como em "leite e ovos".
            val first = parts.first { exact.first <= it.last }
            val last = parts.first { exact.last <= it.last }
            val part = first.first..last.last
            val inside = words.count { it.range.first in part }
            if (inside == asked.size) Spot(note, index, part, part) else Spot(note, index, part, exact)
        }
    }

    /** Os trechos entre vírgulas ou "e", sem os espaços. */
    private fun parts(line: String): List<IntRange> {
        val cuts = separator.findAll(line).map { it.range }.toList()
        val starts = listOf(line.indexOfFirst { it != ' ' }.coerceAtLeast(0)) + cuts.map { it.last + 1 }
        val ends = cuts.map { it.first - 1 } + listOf(line.lastIndex)
        return starts.zip(ends).map { (a, b) -> a..b }.filter { !it.isEmpty() }
    }

    /** O texto da nota sem [range] naquela linha; uma linha que fica vazia sai inteira. */
    fun without(spot: Spot, range: IntRange): String {
        val lines = spot.note.body.lines().toMutableList()
        val line = lines[spot.line]
        val whole = range == spot.part
        val before = line.substring(0, range.first)
        val after = line.substring(range.last + 1)
        val left = when {
            // Sai a separação de antes, para "leite, ovos e pão" virar "leite e pão"; no começo da linha, a de depois.
            whole && before.isNotBlank() -> before.replace(Regex("(?: *[,;] *(?:e +)?| +e +)$"), "") + after
            whole -> after.substring(separator.matchAt(after, 0)?.range?.let { it.last + 1 } ?: 0)
            else -> before.trimEnd() + " " + after.trimStart()
        }.trim()
        if (left.none(Char::isLetterOrDigit)) lines.removeAt(spot.line) else lines[spot.line] = NoteParser.capital(left)
        return lines.joinToString("\n")
    }

    /** O texto sem a linha escrita de número [place], a partir de 1; -1 é a última. Nulo se não houver. */
    fun line(note: Note, place: Int): Pair<String, String>? {
        val lines = note.body.lines()
        val written = lines.indices.filter { lines[it].isNotBlank() }
        val at = written.getOrNull(if (place < 0) written.size + place else place - 1) ?: return null
        return lines[at].trim() to lines.filterIndexed { i, _ -> i != at }.joinToString("\n")
    }
}
