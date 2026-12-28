package app.assistente

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/** Uma nota independente, com título e corpo. Um dos dois pode ficar vazio. */
data class Note(val id: Long, val title: String, val body: String, val changed: Long) {
    val lines get() = body.lines().filter { it.isNotBlank() }

    /** O título ou, sem ele, o começo do texto. */
    val name get() = title.ifEmpty { lines.firstOrNull().orEmpty().let { if (it.length > 40) it.take(40).trimEnd() + "…" else it } }

    /** Como chamá-la no meio de uma frase: "nota Viagem", "lista de compras". */
    val called get() = if (isList(title)) title.replaceFirstChar(Char::lowercase) else "nota ${name.trimEnd('.')}"

    companion object {
        fun isList(title: String) = Regex("listas?\\b.*").matches(AppointmentParser.fold(title))
    }
}

/** Bloco de notas do app, guardado só no aparelho. */
class Notes(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "blocos.tsv")) {
        migrate(context.filesDir)
    }

    /** As mudadas por último vêm primeiro. */
    fun all(): List<Note> = read().sortedByDescending { it.changed }

    fun get(id: Long): Note? = read().firstOrNull { it.id == id }

    /** Grava uma nota nova ou, com [id], muda a que existe. */
    fun put(title: String, body: String, id: Long? = null): Note = synchronized(LOCK) {
        val now = read()
        val time = maxOf(System.currentTimeMillis(), (now.maxOfOrNull { it.changed } ?: 0) + 1)
        val note = Note(id ?: maxOf(time, (now.maxOfOrNull { it.id } ?: 0) + 1), title.replace(Regex("\\s+"), " ").trim(), body.trimEnd(), time)
        save(now.filter { it.id != note.id } + note)
        return note
    }

    /** Escreve cada texto em uma linha no fim da nota. */
    fun append(note: Note, texts: List<String>): Note = synchronized(LOCK) {
        val now = get(note.id) ?: note
        return put(now.title, (listOf(now.body).filter { it.isNotEmpty() } + texts).joinToString("\n"), now.id)
    }

    fun remove(gone: List<Note>): Unit = synchronized(LOCK) {
        val ids = gone.map { it.id }.toSet()
        save(read().filter { it.id !in ids })
    }

    /** As notas com o título que a pessoa disse. "Compras" e "lista de compras" são a mesma. */
    fun titled(said: String): List<Note> {
        val all = all()
        val key = key(said)
        if (key.isEmpty()) return all.filter { said.isNotBlank() && Note.isList(said) && Note.isList(it.title) }
        val named = all.filter { it.title.isNotEmpty() }
        return named.filter { key(it.title) == key }
            .ifEmpty { if (said == NoteParser.LAST) all.take(1) else named.filter { key(it.title).split(' ').containsAll(key.split(' ')) } }
    }

    /** Pelo título ou, se nenhum servir, pelo texto. */
    fun find(said: String): List<Note> = titled(said).ifEmpty {
        val asked = words(said)
        if (asked.isEmpty()) emptyList() else all().filter { words(it.body).containsAll(asked) }
    }

    private fun read(): List<Note> = synchronized(LOCK) {
        if (!file.exists()) return emptyList()
        file.readLines().mapNotNull { line ->
            val p = line.split('\t')
            val id = p[0].toLongOrNull()
            if (p.size == 4 && id != null) Note(id, unescape(p[2]), unescape(p[3]), p[1].toLongOrNull() ?: id) else null
        }
    }

    private fun save(items: List<Note>) {
        write(file, items)
        version++
    }

    companion object {
        private val LOCK = Any()

        /** Muda a cada gravação, para a tela aberta se atualizar. */
        @Volatile
        var version = 0
            private set

        private fun escape(text: String) = text.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n").replace("\t", "\\t")

        private fun unescape(text: String) = Regex("\\\\(.)").replace(text) {
            when (it.groupValues[1]) {
                "n" -> "\n"
                "t" -> "\t"
                else -> it.groupValues[1]
            }
        }

        /** Escreve ao lado e troca, para uma falha no meio não perder o que já havia. */
        private fun write(file: File, items: List<Note>) {
            val next = File(file.path + ".novo")
            next.writeText(items.joinToString("") { "${it.id}\t${it.changed}\t${escape(it.title)}\t${escape(it.body)}\n" })
            check(next.renameTo(file)) { "Notas não gravadas" }
        }

        /** Até a 0.13 havia listas de itens: cada lista vira uma nota com título, e cada anotação solta, uma nota só dela. */
        fun migrate(folder: File): Unit = synchronized(LOCK) {
            val old = File(folder, "notas.tsv")
            if (!old.exists()) return
            val items = old.readLines().map { it.split('\t') }.filter { it.size == 3 && it[0].toLongOrNull() != null }
            val lists = items.filter { it[1].isNotEmpty() }.groupBy { it[1] }
            val notes = items.filter { it[1].isEmpty() }.map { Note(it[0].toLong(), "", it[2], it[0].toLong()) } +
                lists.map { (list, some) -> Note(some[0][0].toLong(), "Lista $list", some.joinToString("\n") { it[2] }, some.last()[0].toLong()) }
            // As leituras marcadas apontavam para o nome da lista; as das anotações soltas seguem só com elas.
            val times = File(folder, "leituras.tsv")
            if (times.exists()) {
                val lines = times.readLines().flatMap { line ->
                    val p = line.split('\t')
                    val name = p.getOrNull(1) ?: return@flatMap emptyList()
                    if (name == "*" || name.toLongOrNull() != null) return@flatMap listOf(line)
                    val ids = notes.filter { if (name.isEmpty()) it.title.isEmpty() else key(it.title) == key(name) }.map { it.id }
                    ids.mapIndexed { i, id -> (listOf(p[0] + if (i == 0) "" else "00$i", "$id") + p.drop(2)).joinToString("\t") }
                }
                val next = File(times.path + ".novo")
                next.writeText(lines.joinToString("") { it + "\n" })
                check(next.renameTo(times)) { "Horários não convertidos" }
            }
            val file = File(folder, "blocos.tsv")
            val kept = Notes(file).read()
            write(file, kept + notes.filter { new -> kept.none { it.id == new.id } })
            old.delete()
            version++
        }

        private fun words(text: String) = AppointmentParser.fold(text).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in SMALL }

        fun key(title: String) = words(title).filter { it !in KINDS }.joinToString(" ")

        fun count(amount: Int) = if (amount == 1) "1 nota" else "$amount notas"

        /** O que falar: o título e, abaixo, o texto. */
        fun describe(notes: List<Note>): String {
            fun one(note: Note, alone: Boolean): String {
                val body = note.lines.joinToString("\n") { it.trim().let { line -> if (line.last() in ".!?:;") line else "$line." } }
                val head = note.title.ifEmpty { if (alone) "" else "Sem título" }
                return listOf(if (head.isEmpty()) "" else if (body.isEmpty()) "$head, sem texto." else "$head:", body).filter { it.isNotEmpty() }.joinToString("\n")
            }
            if (notes.size == 1) return one(notes[0], true)
            return "${count(notes.size)}.\n" + notes.joinToString("\n") { one(it, false) }
        }

        /** As linhas que têm todas as palavras ditas; se uma delas for exatamente o que foi dito, só ela. */
        fun match(lines: List<String>, said: String): List<String> {
            val asked = words(said)
            if (asked.isEmpty()) return emptyList()
            val found = lines.filter { words(it).containsAll(asked) }
            return found.filter { words(it) == asked }.ifEmpty { found }
        }

        private val SMALL = setOf("o", "a", "os", "as", "de", "do", "da", "dos", "das", "um", "uma", "e", "que", "com", "no", "na", "sobre")
        private val KINDS = setOf("lista", "listas", "nota", "anotacao")
    }
}

/** Pedidos ao bloco de notas. [note] é o título dito, ou [NoteParser.LAST]; nulo quando a pessoa não falou de nenhuma. */
sealed interface NoteOrder {
    /** Sem [text], ele pede para ditar. Com [new], cria a nota; senão, continua a que tiver esse título. */
    data class Write(val note: String? = null, val text: String? = null, val new: Boolean = false) : NoteOrder
    data class Read(val note: String? = null, val open: Boolean = false) : NoteOrder
    /** Só os títulos. */
    data object Titles : NoteOrder

    /** Ler sempre na hora marcada. Sem hora em [at], ele pergunta. */
    data class ReadAt(val note: String?, val at: ClockOrder.Alarm) : NoteOrder

    /** Sem [note] nem [time], vale para todos os horários marcados. */
    data class StopReading(val note: String? = null, val time: LocalTime? = null) : NoteOrder
    data object WhenRead : NoteOrder
    data class Open(val note: String? = null) : NoteOrder

    /** Com [text] ou [last], só essa linha; com [clear], todo o texto, mas a nota fica. Com [all], todas as notas. */
    data class Erase(
        val note: String? = null, val text: String? = null, val last: Boolean = false, val clear: Boolean = false, val all: Boolean = false,
    ) : NoteOrder
}

/** Entende pedidos ao bloco de notas. Trabalha no texto original para não perder vírgulas, números e maiúsculas do que foi ditado. */
object NoteParser {
    /** A nota mudada por último. */
    const val LAST = "última"
    private val BRAZIL = Locale.forLanguageTag("pt-BR")

    /** Entre as palavras pode haver pontuação, que chega aqui como espaço. */
    private fun rule(pattern: String) = Regex(pattern.replace(Regex(" (?![*?+])"), " +"))

    private const val PLEASE = "^ *(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?(?:(?:eu |voce )?(?:pode |consegue |poderia |quero que voce |quero |queria |preciso |vou |gostaria de )?)?(?:me )?"
    private const val PAD = "(?:(?:bloco|bloquinho|caderno) de (?:notas|anotacoes)|bloquinho|notas|anotacoes|(?:itens|coisas) (?:registrad[oa]s|anotad[oa]s))"
    private const val MY = "(?:(?:o|a|os|as|essa|esta) )?(?:meu |minha |meus |minhas )?"
    private const val AT = "(?:no|na|nos|nas|em|ao|a|aos|as|para o|para a|pra|pro|do|da|dos|das|dentro da|nessa)"
    private const val IN = "(?:na|nessa|nesta|em|para a|pra|dentro da)"

    /** "Chamada Viagem", "com o título Viagem", "da viagem". */
    private const val LINK = "(?:chamad[oa]|intitulad[oa]|com (?:o )?(?:titulo|nome)(?: de)?|(?:de|do) titulo|que (?:fala|diz)(?: (?:de|do|da|sobre))?|d[aeo]s?|sobre(?: [ao]s?)?)"
    private const val TITLE = "((?!(?:que|e|ou|para|pra|por favor|em voz|fiscal|fiscais|promissoria|de credito)\\b)[a-z0-9]+(?: [a-z0-9]+){0,6}?)"
    private const val LIST = "(listas?(?: d[aeo]s? [a-z0-9]+(?: (?!(?:que|e|com|para|pra)\\b)[a-z0-9]+){0,3}?)?)"

    /** Uma nota só. Três grupos: a última, o título ou a lista. */
    private const val ONE = "(?:(ultima) (?:nota|anotacao)|(?:nota|anotacao) (?:$LINK )?$TITLE|$LIST)"

    private val write = rule("$PLEASE(?:anot[ae]r?|escrev[ae]r?|escrever|registr[ae]r?|dit[ae]r?)(?= |$)")
    private val put = rule("$PLEASE(?:colo(?:ca|car|que)|adicion[ae]r?|bot[ae]r?|acrescent[ae]r?|inclu(?:i|ir|a)|poe|por|ponha)(?= |$)")
    private val erase = rule("$PLEASE(?:apag(?:a|ue|ar)|delet[ae]r?|exclu(?:i|ir|a)|remov[ae]r?|remover|tir[ae]r?|risc(?:a|ar|que)|limp[ae]r?|esvazi(?:a|e|ar))(?= |$)")
    private val clearing = rule("$PLEASE(?:limp|esvazi)")
    private const val MAKE = "(?:cri(?:a|e|ar)|fa(?:z|ca|zer)|tom[ae]r?|comec(?:a|e|ar)|inici[ae]r?|adicion[ae]r?)"
    private val create = rule("$PLEASE(?:$MAKE (?:a )?|abr(?:a|e|ir) (?=uma |nova ))?(?:uma )?(?:nova )?(?:nota|anotacao)(?: nova)?(?= |$)")
    private val createList = rule("$PLEASE$MAKE (?:uma |a )?(?:nova )?$LIST(?: com (.+))? *$")
    private val titled = rule("^ *(?:$LINK)(?= )")
    private val body = rule(" (?:e )?(?:dizendo|escrito|escrevendo|(?:com|e) (?:o )?(?:texto|corpo|conteudo)|(?:e )?no corpo|e (?:escrev[ae]|anot[ae])(?: nela)?|que diz)(?: que)?(?= |$)")

    private val read = "le|leia|ler|recit[ae]r?|fal[ae]r?|diz|diga|dizer|ouvir|repit[ae]|repetir|cont[ae]r?"
    private val look = "$read|mostr[ae]r?|list[ae]r?|ver|abr[ae]|abrir|acess[ae]r?|quais (?:sao|as|os)|qual e|como (?:esta|ta)"
    private const val TAIL = "((?: e)?(?: (?:me )?(?:le|leia|ler|recit[ae]r?|fal[ae]r?|diz|diga|dizer|ouvir|cont[ae]r?))?(?: (?:tod[oa]s )?(?:(?:os|as|o|a) )?(?:itens|notas|anotacoes|registros|tudo|que (?:tem|esta|eu).*|para mim|pra mim|em voz alta|por favor|registrad[oa]s|anotad[oa]s|jarvis))*) *$"
    private const val THERE = "(?:o )?que (?:eu )?(?:tem|ha|esta|tenho)(?: (?:escrito|anotado))?"
    private val ask = rule(
        "$PLEASE(?:(?:$look) )?(?:tod[oa]s )?(?:$MY$PAD|(?:tudo )?(?:o )?que (?:eu )?(?:anotei|escrevi|ditei|registrei)|$THERE $AT $MY$PAD)$TAIL",
    )
    private val askOne = rule("$PLEASE(?:(?:$read|mostr[ae]r?|ver|abr[ae]|abrir|acess[ae]r?) (?:$THERE $AT )?|$THERE $AT |(?=listas? ))$MY$ONE$TAIL")
    private val askLast = rule("$PLEASE(?:$read|abr[ae]|abrir) (?:a |minha )?(?:nota|anotacao) *$")
    private val titles = rule(
        "$PLEASE(?:quais (?:sao )?|quantas |list[ae]r? |(?:mostr|diz|dig|fal)[a-z]* (?=.*titulos))(?:(?:os |as )?titulos d[ae]s? )?(?:(?:as|minhas|todas) )*(?:notas|anotacoes)(?: (?:que )?(?:eu )?(?:tenho|tem|existem|salvas|guardadas|no bloco de notas))* *$",
    )
    private val opening = rule("$PLEASE(?:abr[ae]|abrir|acess[ae]r?) ")
    private val reading = rule("(?:^| )(?:$read)(?: |$)")
    /** "Abra o bloco de notas e escreva: comprar leite." */
    private val openWrite = rule("$PLEASE(?:abr[ae]|abrir|acess[ae]r?) $MY$PAD e (?=(?:anot|escrev|registr))")

    private const val HOUR = "(?:horarios?|horas?|leituras?|lembretes?)"
    private const val VERBS = "(?:ler|leia|le|recitar|recite|leitura|falar|fale)"
    private val stopReading = rule(
        "$PLEASE(?:(?:cancel|desmar|desativ|par|tir|apag|remov|exclu|delet|deslig)[a-z]* (?:(?:o|a|os|as|todos|todas|meu|minha|meus|minhas) )*(?:de $VERBS|$HOUR(?: marcad[oa]s?)?(?: (?:de|da|para|pra) $VERBS)?)" +
            "|nao (?:precisa |quero que voce )?(?:mais )?$VERBS(?: mais)?)(?= |$)",
    )
    private val plan = rule(
        "$PLEASE(?:marc|marq|program|agend|defin|colo[cq]|bot|cri|ativ)[a-z]* (?:(?:um|uma|o|a) )?(?:$HOUR )?(?:(?:de|da|para|pra|que) )?(?:(?:voce|eu) )?(?:me )?$VERBS(?= |$)",
    )
    private val whenRead = rule(
        "(?=.*(?:$VERBS|leituras|$PAD|notas?|listas?)(?: |$))$PLEASE(?:(?:a )?que horas|quando|quais (?:sao )?(?:os |as )?$HOUR|(?:mostr|list|diz|dig)[a-z]* (?:os |as )?$HOUR)(?: (?:voce|vai|estao|marcad[oa]s?|de|da|para|pra|$VERBS))*(?: (?:d[ae] )?$MY(?:$PAD|nota .+|lista .+))?(?: marcad[oa]s?)?" +
            "|$PLEASE(?:quais (?:sao )?(?:as )?|(?:mostr|list)[a-z]* (?:as )?)?(?:minhas )?leituras marcadas",
    )
    /** O que sobra depois de tirar o verbo e o horário: vazio, as notas ou uma delas. */
    private const val END = "(?: (?:mais|em voz alta|para mim|pra mim|por favor))* *$"
    private val reads = rule("^ *(?:(?:d[aeo]s? )?(?:tod[oa]s )?$MY$PAD)?$END")
    private val readsOne = rule("^ *(?:d[aeo]s? )?$MY$ONE$END")
    private val loose = Regex("^(?:(?:para|pra|e|a|as|no|na|em) )+(?=(?:$read)\\b)|(?: (?:para|pra|a|as|e|no|na|em|sempre|horario))+$")

    private val atEnd = rule(" (?:$AT $MY(?:$PAD|$LIST)|$IN $MY(?:(ultima) (?:nota|anotacao)|(?:nota|anotacao) (?:$LINK )?$TITLE))(?: por favor)? *$")
    private val fromEnd = rule(" (?:da|do|das|dos|de|na|no) $MY(?:$PAD|$ONE) *$")
    private val padStart = rule("^ *$AT $MY$PAD(?: que)?(?= |$)")
    private val lastStart = rule("^ *$IN (?:minha )?ultima (?:nota|anotacao)(?: que)?(?= |$)")
    private val listStart = rule("^ *$AT $MY(listas?(?: d[aeo]s? [a-z0-9]+)?)(?: que)?(?= |$)")
    private val noteStart = rule("^ *$IN $MY(?:nota|anotacao) (?:$LINK )?(?=[a-z0-9])")
    private val lead = rule("^ *(?:(?:ai|para mim|pra mim|por favor|(?:uma |a )?(?:nota|anotacao)|o seguinte|que|dizendo|sobre) )+")
    private val leadOnly = rule("^ *(?:ai|para mim|pra mim|por favor|(?:uma |a )?(?:nota|anotacao)|o seguinte|que|isso|o que eu (?:ditar|falar|disser)|uma coisa|uns itens)(?: (?:para mim|pra mim|por favor|ai|que|o que eu (?:ditar|falar|disser)))* *$")
    private val everything = rule("^ *(?:(?:tod[oa]s )?$MY$PAD|tudo(?: $AT $MY$PAD)?|(?:tudo )?(?:o )?que (?:eu )?(?:anotei|escrevi|ditei)|tod[oa]s (?:os itens|as notas) $AT $MY$PAD) *$")
    private val content = rule("^ *(?:tudo|(?:todo )?o (?:texto|conteudo|corpo)|tod[oa]s (?:os|as) (?:itens|linhas)) *$")
    private val whole = rule("^ *$MY(?:toda (?:a )?)?$ONE *$")
    private val bareLast = rule("^ *(?:a )?ultima *$")
    private val bare = rule("^ *$MY(?:nota|anotacao) *$")
    private val lastItem = rule("^ *(?:o ultimo item|a ultima linha) *$")

    private val music = rule("listas? de (?:reproducao|musicas?|transmissao)|playlist")
    private val message = rule("^ *(?:uma? |o )?(?:mensagem|email|e mail|zap|whatsapp|texto|poema|historia|resposta|carta)(?= |$)")
    private val agenda = rule("(?:^| )(?:agenda|compromisso|evento|calendario)(?= |$)")
    private val split = Regex(" *[,;] *(?:e +)?| +e +(?=\\S)")

    /** [titles] são os títulos que existem: ajudam a saber onde um deles acaba. */
    fun parse(spoken: String, now: LocalDateTime, titles: List<String> = emptyList()): NoteOrder? {
        val text = Said(spoken)
        if (music.containsMatchIn(text.soft)) return null
        val known = titles.map(Notes::key).toSet()
        val one = askOne.find(text.soft)?.let { match -> one(match) { text.part(it) } to match }
        // "Leia a nota Reunião das 10h" é um título, não um horário para ler.
        if (one == null || Notes.key(one.first) !in known) timed(spoken, now)?.let { return it }
        if (this.titles.matches(text.soft)) return NoteOrder.Titles
        text.take(openWrite)
        val opens = opening.containsMatchIn(text.soft)
        ask.find(text.soft)?.let { return reading(null, opens, it) }
        if (askLast.matches(text.soft)) return if (opens) NoteOrder.Open(LAST) else NoteOrder.Read(LAST)
        createList.find(text.soft)?.let { match ->
            return NoteOrder.Write(tidy(text.part(match.groups[1]!!.range)), match.groups[2]?.let { tidy(text.part(it.range)) }, new = true)
        }
        if (text.take(create) != null) return create(text)
        one?.let { (name, match) -> return reading(name, opens, match) }
        val clears = clearing.containsMatchIn(text.soft)
        if (text.take(erase) != null) return erase(text, clears)
        val writes = text.take(write) != null
        if (!writes && text.take(put) == null) return null
        val place = place(text, titles)
        if (!writes && place == null) return null
        if (place == null && (agenda.containsMatchIn(text.soft) || message.containsMatchIn(text.soft))) return null
        val note = place?.ifEmpty { null }
        if (text.soft.isBlank() || leadOnly.matches(text.soft)) return NoteOrder.Write(note)
        text.take(lead)
        return NoteOrder.Write(note, tidy(text.original))
    }

    private fun reading(note: String?, opens: Boolean, match: MatchResult) = when {
        !opens -> NoteOrder.Read(note)
        reading.containsMatchIn(match.groupValues.last()) -> NoteOrder.Read(note, open = true)
        else -> NoteOrder.Open(note)
    }

    /** O título dito nos três grupos de [ONE], a partir de [first]. */
    private fun one(match: MatchResult, first: Int = 1, part: (IntRange) -> String): String {
        if (match.groups[first] != null) return LAST
        return tidy(part((match.groups[first + 1] ?: match.groups[first + 2])!!.range)).orEmpty()
    }

    /** O que vem depois de "crie uma nota": o título, o texto, os dois ou nada. */
    private fun create(text: Said): NoteOrder {
        if (text.soft.isBlank() || leadOnly.matches(text.soft)) return NoteOrder.Write(new = true)
        if (text.take(titled) == null) {
            text.take(lead)
            return NoteOrder.Write(text = tidy(text.original), new = true)
        }
        val colon = Regex("[:;]").find(text.original)?.range
        val at = listOfNotNull(body.find(text.soft)?.range, colon).minByOrNull { it.first }
        val title = if (at == null) text.original else text.original.substring(0, at.first)
        return NoteOrder.Write(tidy(title), at?.let { tidy(text.original.substring(it.last + 1)) }, new = true)
    }

    /** "Leia minhas notas todo dia às 8h", "cancele a leitura das notas". */
    private fun timed(spoken: String, now: LocalDateTime): NoteOrder? {
        val text = AppointmentParser.Text(spoken)
        if (whenRead.matches(text.folded)) return NoteOrder.WhenRead
        if (text.take(stopReading) != null) {
            val time = ClockParser.moment(text, now).time
            if (reads.matches(text.folded)) return NoteOrder.StopReading(time = time)
            val match = readsOne.matchEntire(text.folded) ?: return null
            return NoteOrder.StopReading(one(match) { text.original.substring(it) }, time)
        }
        val asked = text.take(plan) != null
        if (!asked && !reading.containsMatchIn(text.folded)) return null
        val at = ClockParser.moment(text, now)
        if (at.time == null && at.days.isEmpty() && !asked) return null
        text.trimTo(loose)
        if (asked && text.folded.isBlank()) return null
        if ((if (asked) reads else ask).matches(text.folded)) return NoteOrder.ReadAt(null, at)
        val match = (if (asked) readsOne else askOne).matchEntire(text.folded) ?: return null
        return NoteOrder.ReadAt(one(match) { text.original.substring(it) }, at)
    }

    private fun erase(text: Said, clears: Boolean): NoteOrder? {
        if (text.soft.isBlank()) return null
        if (everything.matches(text.soft)) return NoteOrder.Erase(all = true)
        if (bareLast.matches(text.soft)) return NoteOrder.Erase(LAST)
        if (bare.matches(text.soft)) return NoteOrder.Erase()
        whole.find(text.soft)?.let { match -> return NoteOrder.Erase(one(match) { text.part(it) }, clear = clears) }
        val match = fromEnd.find(text.soft) ?: return null
        val pad = match.groups.drop(1).all { it == null }
        val note = if (pad) null else one(match) { text.part(it) }
        text.cut(match.range)
        return when {
            pad -> NoteOrder.Erase(if (lastItem.matches(text.soft)) LAST else tidy(without(text.original)))
            lastItem.matches(text.soft) -> NoteOrder.Erase(note, last = true)
            content.matches(text.soft) -> NoteOrder.Erase(note, clear = true)
            else -> NoteOrder.Erase(note, tidy(without(text.original)))
        }
    }

    private fun without(text: String) = text.replace(Regex("^ *(?:o|a|os|as) +", RegexOption.IGNORE_CASE), "")

    /** Tira "na nota Viagem" do texto. Vazio quer dizer o bloco de notas, sem dizer qual. */
    private fun place(text: Said, titles: List<String>): String? {
        atEnd.find(text.soft)?.takeIf { text.soft.substring(0, it.range.first).isNotBlank() }?.let { match ->
            val (list, last, title) = match.groups.drop(1)
            val name = if (last != null) LAST else (list ?: title)?.let { tidy(text.part(it.range)) }.orEmpty()
            text.cut(match.range)
            return name
        }
        if (text.take(padStart) != null) return ""
        if (text.take(lastStart) != null) return LAST
        listStart.find(text.soft)?.let { match ->
            val from = match.groups[1]!!.range.first
            val whole = known(text, from, titles)
            val name = tidy(text.part(whole ?: match.groups[1]!!.range))
            text.cut(if (whole == null) match.range else 0..whole.last)
            return name
        }
        val start = noteStart.find(text.soft) ?: return null
        val from = start.range.last + 1
        val rest = text.soft.substring(from)
        val stop = Regex("[:;,]").find(text.original, from)?.range ?: Regex(" que ").find(text.soft, from)?.range
        val range = known(text, from, titles) ?: when {
            stop != null -> from until stop.first
            // Sem saber onde o título acaba, vale a primeira palavra; um título curto e mais nada é um ditado.
            rest.trim().split(Regex(" +")).size <= 2 -> from until text.soft.length
            else -> from until from + rest.indexOf(' ')
        }
        val name = tidy(text.part(range))
        text.cut(0..range.last)
        return name
    }

    /** O título mais longo dos que existem que começa em [from]. */
    private fun known(text: Said, from: Int, titles: List<String>): IntRange? = titles.mapNotNull { title ->
        val soft = Said(title).soft.trim().split(Regex(" +")).filter { it.isNotEmpty() }
        if (soft.isEmpty()) null else Regex(soft.joinToString(" +") { Regex.escape(it) } + "(?= |$)").matchAt(text.soft, from)?.range
    }.maxByOrNull { it.last }

    private val untitled = Regex(
        "(?:(?:pode ser |deixa |fica )?sem (?:titulo|nome)|nao(?: (?:precisa|quero|tem))?(?: (?:de )?(?:titulo|nome))?|nenhum|sem|tanto faz)(?: (?:por favor|obrigad[oa]))?",
    )
    private val giveUp = Regex("(?:cancela|cancelar|cancele|deixa(?: (?:pra|para) la)?|esquece|esqueca|desisto)(?: .*)?")
    private val naming = rule("^ *(?:(?:o )?(?:titulo|nome) (?:e|vai ser|pode ser|sera)|pode ser|chama|bota|coloca|poe) ")

    /** A resposta a "qual é o título?". Vazio é sem título; nulo, desistiu. */
    fun title(spoken: String): String? {
        val text = Said(spoken)
        val soft = text.soft.trim().replace(Regex(" +"), " ")
        if (giveUp.matches(soft)) return null
        if (untitled.matches(soft)) return ""
        text.take(naming)
        return tidy(text.original).orEmpty()
    }

    /** Separa "leite, ovos e pão" quando é para uma lista. */
    fun items(text: String): List<String> = text.split(split).mapNotNull(::tidy)

    /** A primeira letra maiúscula, sem a pontuação solta das pontas. */
    fun tidy(text: String): String? = text.trim(' ', ',', ':', ';', '.', '-').replaceFirstChar { it.titlecase(BRAZIL) }.ifEmpty { null }

    private val done = Regex(
        "(?:(?:e )?(?:pronto|terminei|acabou|acabei|fim|e so|so|encerr\\w+|finaliz\\w+|pode (?:parar|encerrar|fechar)|para de anotar|por enquanto e so|mais nada|e isso))(?: (?:isso|obrigad[oa]|valeu|por hoje|mesmo|jarvis|por enquanto))*",
    )

    fun endsDictation(spoken: String) = CommandParser.endsConversation(spoken) ||
        done.matches(AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim())

    private val keep = Regex("\\b(?:nao|nunca|deix\\w+|esque\\w+|nada|nem|negativo|pare|mant[eh]\\w*|cancel\\w*)\\b")
    private val yes = Regex("\\b(?:sim|pode|isso|confirm\\w*|ok|okay|claro|certo|perfeito|beleza|positivo|exat\\w+|apag\\w+)\\b")

    /** Verdadeiro só com um sim claro; na dúvida, "não" vence. */
    fun confirmsErase(spoken: String): Boolean? {
        val folded = AppointmentParser.fold(spoken)
        return if (keep.containsMatchIn(folded)) false else if (yes.containsMatchIn(folded)) true else null
    }

    /** O texto como veio e uma cópia sem acentos nem pontuação, com os mesmos índices. */
    private class Said(spoken: String) {
        var original = spoken.replace(Regex("\\s+"), " ").trim()
            private set
        val soft get() = AppointmentParser.fold(original).map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")

        fun part(range: IntRange) = original.substring(range).trim()

        fun cut(range: IntRange) {
            original = original.removeRange(range)
        }

        fun take(regex: Regex): MatchResult? = regex.find(soft)?.also { cut(it.range) }
    }
}
