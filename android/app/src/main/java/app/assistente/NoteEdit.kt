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

    /** Os itens da lista que, juntos, são tudo o que foi dito: a transcrição junta "leite, ovos" em "leite ovos". */
    fun items(note: Note, said: String): List<String> {
        fun words(text: String) = word.findAll(AppointmentParser.fold(text)).map { it.value }.filter { it !in small }.toList()
        var left = words(said)
        val found = mutableListOf<String>()
        for (line in note.lines.sortedByDescending { words(it).size }) {
            val item = words(line)
            val at = if (item.isEmpty()) -1 else (0..left.size - item.size).firstOrNull { i -> item.indices.all { same(left[i + it], item[it]) } } ?: -1
            if (at < 0) continue
            left = left.take(at) + left.drop(at + item.size)
            found += line
        }
        return if (left.isEmpty() && found.size > 1) found else emptyList()
    }

    /** O resultado de [apply]. [recent] é quantos itens do fim foram ditos agora; [left], o que sobrou de um item cortado. */
    data class Edited(
        val body: String, val recent: Int, val added: Int, val gone: List<String>, val left: String?, val missed: List<String>, val blocked: Boolean,
    ) {
        /** O que aconteceu, para dizer à pessoa. */
        fun tell(): String {
            val did = listOfNotNull("anotei".takeIf { added > 0 }, gone.joinToString(" e ").ifEmpty { null }?.let { "apaguei $it" }).joinToString(" e ")
            return listOfNotNull(
                NoteParser.capital(did).ifEmpty { null }, left?.let { "Ficou: ${it.trimEnd('.')}" },
                missed.joinToString(" e ").ifEmpty { null }?.let { "Não encontrei $it na lista" },
                "Para apagar o que já estava nela, desbloqueie o celular".takeIf { blocked },
            ).ifEmpty { listOf("Não entendi o que apagar") }.joinToString("") { "$it. " }.trim()
        }
    }

    /**
     * Põe e tira itens na ordem em que foram ditos. Os últimos [recent] itens são deste ditado.
     * Só neles vale cortar parte de um item, porque a transcrição junta "uva, maçã" em "uva maçã". Com [locked], só eles podem sair.
     */
    fun apply(note: Note, steps: List<NoteParser.Step>, recent: Int = 0, locked: Boolean = false): Edited {
        var body = note.body
        var fresh = recent
        var added = 0
        var left: String? = null
        var blocked = false
        val gone = mutableListOf<String>()
        val missed = mutableListOf<String>()
        fun size() = if (body.isEmpty()) 0 else body.lines().size
        fun leave(next: String, name: String, new: Boolean) {
            val before = size()
            body = next
            if (new) fresh -= before - size()
            gone += name.trimEnd('.')
        }

        /** Tira [said]; falso se não achou. */
        fun drop(said: String): Boolean {
            val now = note.copy(body = body)
            val found = find(now, said)
            fun new(spot: Spot) = spot.line >= size() - fresh
            val spot = found.lastOrNull { it.sure && new(it) } ?: found.lastOrNull { it.sure } ?: found.lastOrNull(::new) ?: return false
            if (locked && !new(spot)) {
                blocked = true
                return true
            }
            val rows = size()
            leave(without(spot, if (spot.sure) spot.part else spot.exact), if (spot.sure) spot.partText else spot.exactText, new(spot))
            left = if (size() == rows) body.lines()[spot.line] else null
            return true
        }
        for (step in steps) {
            if (!step.drop) {
                val items = NoteParser.items(step.text)
                body = (listOf(body).filter { it.isNotEmpty() } + items).joinToString("\n")
                fresh += items.size
                added += items.size
                continue
            }
            val order = NoteParser.dropped(step.text) ?: continue
            val place = order.line
            val said = order.text
            if (place != null) {
                val cut = line(note.copy(body = body), place)
                val new = place == -1 && fresh > 0
                if (cut == null) missed += "esse item" else if (locked && !new) blocked = true else leave(cut.second, cut.first, new)
            } else if (said != null && !drop(said)) {
                val each = items(note.copy(body = body), said).ifEmpty { NoteParser.items(said) }
                if (each.size < 2) missed += said else missed += each.filterNot(::drop)
            }
        }
        return Edited(body, fresh, added, gone, left, missed, blocked)
    }

    private fun spots(note: Note, index: Int, line: String, asked: List<String>): List<Spot> {
        val folded = AppointmentParser.fold(line)
        val words = word.findAll(folded).filter { it.value !in small || it.value in asked }.toList()
        val parts = parts(folded, note.list)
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

    private val sentence = Regex("(?<=[.!?…]) +(?=\\S)")

    /** Em um texto livre, cada frase é um pedaço; em uma lista, o item inteiro. */
    private fun sentences(line: String, list: Boolean): List<IntRange> {
        if (list) return listOf(line.indices)
        val cuts = sentence.findAll(line).map { it.range }.toList()
        return (listOf(0) + cuts.map { it.last + 1 }).zip(cuts.map { it.first - 1 } + listOf(line.lastIndex)) { a, b -> a..b }
    }

    /** Os trechos entre vírgulas ou "e", sem os espaços. */
    private fun parts(line: String, list: Boolean): List<IntRange> = sentences(line, list).flatMap { one ->
        parts(line.substring(one)).map { it.first + one.first..it.last + one.first }
    }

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
        val end = line[range.last].toString().takeIf { it in ".!?…" && after.isNotBlank() }.orEmpty()
        val left = when {
            // Sai uma frase inteira, ou o começo dela, do meio de um texto.
            whole && before.trimEnd().lastOrNull().let { it != null && it in ".!?…" } ->
                before.trimEnd() + " " + NoteParser.capital(after.substring(separator.matchAt(after, 0)?.range?.let { it.last + 1 } ?: 0).trimStart())
            // Sai a separação de antes, para "leite, ovos e pão" virar "leite e pão"; no começo da linha, a de depois.
            whole && before.isNotBlank() -> before.replace(Regex("(?: *[,;] *(?:e +)?| +e +)$"), "") + end + after
            whole -> after.substring(separator.matchAt(after, 0)?.range?.let { it.last + 1 } ?: 0)
            else -> before.trimEnd() + " " + after.trimStart()
        }.trim()
        if (left.none(Char::isLetterOrDigit)) lines.removeAt(spot.line) else lines[spot.line] = NoteParser.capital(left)
        return lines.joinToString("\n")
    }

    /** O texto sem o item ou a frase de número [place], a partir de 1; -1 é a última. Nulo se não houver. */
    fun line(note: Note, place: Int): Pair<String, String>? {
        val lines = note.body.lines()
        val written = lines.indices.filter { lines[it].isNotBlank() }.flatMap { i -> sentences(lines[i], note.list).map { i to it } }
        val at = written.getOrNull(if (place < 0) written.size + place else place - 1) ?: return null
        val (row, range) = at
        val line = lines[row]
        val left = (line.substring(0, range.first).trimEnd() + " " + line.substring(range.last + 1).trimStart()).trim()
        return line.substring(range).trim() to lines.mapIndexedNotNull { i, old -> if (i != row) old else left.ifEmpty { null } }.joinToString("\n")
    }
}
