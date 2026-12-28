package app.assistente

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/** Bloco de notas do app, guardado só no aparelho. Cada item é uma linha; a lista vazia guarda as anotações soltas. */
class Notes(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "notas.tsv"))

    /** [list] vem como foi dita, com a preposição: "de compras", "do mercado". */
    data class Item(val id: Long, val list: String, val text: String)

    fun all(): List<Item> = synchronized(LOCK) {
        if (!file.exists()) return emptyList()
        file.readLines().mapNotNull { line ->
            val parts = line.split('\t')
            val id = parts[0].toLongOrNull()
            if (parts.size == 3 && id != null) Item(id, parts[1], parts[2]) else null
        }
    }

    fun list(name: String) = all().filter { key(it.list) == key(name) }

    /** Os nomes das listas que têm itens, sem as anotações soltas. */
    fun lists() = all().map { it.list }.filter { it.isNotEmpty() }.distinctBy(::key)

    fun add(list: String, texts: List<String>): Unit = synchronized(LOCK) {
        val now = all()
        // Mantém o nome já usado: "do mercado" e "de mercado" são a mesma lista.
        val name = now.firstOrNull { key(it.list) == key(list) }?.list ?: clean(list)
        var id = maxOf(System.currentTimeMillis(), (now.maxOfOrNull { it.id } ?: 0) + 1)
        save(now + texts.map(::clean).filter { it.isNotEmpty() }.map { Item(id++, name, it) })
    }

    fun change(id: Long, text: String): Unit = synchronized(LOCK) {
        save(all().map { if (it.id == id && clean(text).isNotEmpty()) it.copy(text = clean(text)) else it })
    }

    fun remove(items: List<Item>): Unit = synchronized(LOCK) {
        val gone = items.map { it.id }.toSet()
        save(all().filter { it.id !in gone })
    }

    /** Escreve ao lado e troca, para uma falha no meio não perder o que já havia. */
    private fun save(items: List<Item>) {
        val next = File(file.path + ".novo")
        next.writeText(items.joinToString("") { "${it.id}\t${it.list}\t${it.text}\n" })
        check(next.renameTo(file)) { "Notas não gravadas" }
        version++
    }

    private fun clean(text: String) = text.replace(Regex("\\s+"), " ").trim()

    companion object {
        private val LOCK = Any()

        /** Muda a cada gravação, para a tela aberta se atualizar. */
        @Volatile
        var version = 0
            private set

        private fun key(list: String) = AppointmentParser.fold(list).replace(Regex("^d[aeo]s? "), "")

        fun same(one: String, other: String) = key(one) == key(other)

        fun title(list: String) = if (list.isEmpty()) "Anotações" else "Lista $list"

        fun count(amount: Int) = if (amount == 1) "1 item" else "$amount itens"

        /** O que falar: um item por linha, e cada lista com o seu nome. */
        fun describe(items: List<Item>): String {
            val groups = items.groupBy { it.list }.toSortedMap(compareBy({ it.isNotEmpty() }, { it }))
            return groups.entries.joinToString("\n") { (list, some) ->
                val head = if (list.isEmpty()) if (some.size == 1) "1 anotação" else "${some.size} anotações" else "${title(list)}, ${count(some.size)}"
                "$head:\n" + some.joinToString("\n") { it.text.trimEnd('.') + "." }
            }
        }

        /** Os itens que têm todas as palavras ditas; se um deles for exatamente o que foi dito, só ele. */
        fun match(items: List<Item>, said: String): List<Item> {
            fun words(text: String) = AppointmentParser.fold(text).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in SMALL }
            val asked = words(said)
            if (asked.isEmpty()) return emptyList()
            val found = items.filter { words(it.text).containsAll(asked) }
            return found.filter { words(it.text) == asked }.ifEmpty { found }
        }

        private val SMALL = setOf("o", "a", "os", "as", "de", "do", "da", "dos", "das", "um", "uma", "e", "que", "com", "no", "na", "sobre")
    }
}

/** Pedidos ao bloco de notas. [list] nula quer dizer que a pessoa não falou de nenhuma lista. */
sealed interface NoteOrder {
    /** Sem [text], ele pede para ditar. */
    data class Write(val list: String? = null, val text: String? = null) : NoteOrder
    data class Read(val list: String? = null, val open: Boolean = false) : NoteOrder
    /** Ler sempre na hora marcada. Sem hora em [at], ele pergunta. */
    data class ReadAt(val list: String?, val at: ClockOrder.Alarm) : NoteOrder

    /** Sem [list] nem [time], vale para todos os horários marcados. */
    data class StopReading(val list: String? = null, val time: LocalTime? = null) : NoteOrder
    data object WhenRead : NoteOrder
    data class Open(val list: String? = null) : NoteOrder
    data class Erase(val list: String? = null, val text: String? = null, val last: Boolean = false, val all: Boolean = false) : NoteOrder
}

/** Entende pedidos ao bloco de notas. Trabalha no texto original para não perder vírgulas, números e maiúsculas do que foi ditado. */
object NoteParser {
    private val BRAZIL = Locale.forLanguageTag("pt-BR")

    /** Entre as palavras pode haver pontuação, que chega aqui como espaço. */
    private fun rule(pattern: String) = Regex(pattern.replace(Regex(" (?![*?+])"), " +"))

    private const val PLEASE = "^ *(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?(?:(?:eu |voce )?(?:pode |consegue |poderia |quero que voce |quero |queria |preciso |vou |gostaria de )?)?(?:me )?"
    private const val PAD = "(?:(?:bloco|bloquinho|caderno) de (?:notas|anotacoes)|bloquinho|notas|anotacoes|(?:itens|coisas) (?:registrad[oa]s|anotad[oa]s))"
    private const val LIST = "listas?(?: (d[aeo]s? [a-z0-9]+(?:(?! (?:que|e|para|pra)\\b) [a-z0-9]+){0,3}))?"
    private const val MY = "(?:(?:o|a|os|as) )?(?:meu |minha |meus |minhas )?"
    private const val AT = "(?:no|na|nos|nas|em|ao|a|aos|as|para o|para a|pra|pro|do|da|dos|das)"

    private val write = rule("$PLEASE(?:anot[ae]r?|escrev[ae]r?|escrever|registr[ae]r?|dit[ae]r?)(?= |$)")
    private val put = rule("$PLEASE(?:colo(?:ca|car|que)|adicion[ae]r?|bot[ae]r?|acrescent[ae]r?|inclu(?:i|ir|a)|poe|por|ponha)(?= |$)")
    private val create = rule("$PLEASE(?:(?:cri(?:a|e|ar)|fa(?:z|ca|zer)|tom[ae]r?|comec(?:a|e|ar)|inici[ae]r?|abr(?:a|e|ir)) )?(?:um|uma|a )? ?(?:nova )?(?:nota|anotacao)(?= |$)")
    private val createList = rule("$PLEASE(?:cri(?:a|e|ar)|fa(?:z|ca|zer)|comec(?:a|e|ar)|inici[ae]r?) (?:um|uma|a )? ?(?:nova )?$LIST *$")
    private val erase = rule("$PLEASE(?:apag(?:a|ue|ar)|delet[ae]r?|exclu(?:i|ir|a)|remov[ae]r?|remover|tir[ae]r?|risc(?:a|ar|que)|limp[ae]r?|esvazi(?:a|e|ar))(?= |$)")
    private val read = "le|leia|ler|recit[ae]r?|fal[ae]r?|diz|diga|dizer|ouvir|repit[ae]|repetir|cont[ae]r?"
    private val look = "$read|mostr[ae]r?|list[ae]r?|ver|abr[ae]|abrir|acess[ae]r?|quais (?:sao|as|os)|qual e|como (?:esta|ta)"
    private val ask = rule(
        "$PLEASE(?:(?:$look) )?(?:tod[oa]s )?(?:$MY(?:$PAD|$LIST)|(?:tudo )?(?:o )?que (?:eu )?(?:anotei|escrevi|ditei|registrei)|(?:o )?que (?:eu )?(?:tem|ha|esta|tenho)(?: (?:escrito|anotado))? $AT (?:meu |minha |meus |minhas )?(?:$PAD|$LIST))" +
            "((?: e)?(?: (?:me )?(?:$read))?(?: (?:tod[oa]s )?(?:(?:os|as|o|a) )?(?:itens|notas|anotacoes|registros|tudo|que (?:tem|esta|eu).*|para mim|pra mim|em voz alta|por favor|registrad[oa]s|anotad[oa]s|jarvis))*) *$",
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
        "(?=.*(?:$VERBS|leituras|$PAD|listas?)(?: |$))$PLEASE(?:(?:a )?que horas|quando|quais (?:sao )?(?:os |as )?$HOUR|(?:mostr|list|diz|dig)[a-z]* (?:os |as )?$HOUR)(?: (?:voce|vai|estao|marcad[oa]s?|de|da|para|pra|$VERBS))*(?: $MY(?:$PAD|$LIST))?(?: marcad[oa]s?)?" +
            "|$PLEASE(?:quais (?:sao )?(?:as )?|(?:mostr|list)[a-z]* (?:as )?)?(?:minhas )?leituras marcadas",
    )
    /** O que sobra depois de tirar o verbo e o horário: vazio, as notas ou uma lista. */
    private val reads = rule("^ *(?:(?:d[aeo]s? )?(?:tod[oa]s )?$MY(?:$PAD|$LIST))?(?: (?:mais|em voz alta|para mim|pra mim|por favor))* *$")
    private val loose = Regex("^(?:(?:para|pra|e|a|as|no|na|em) )+(?=(?:$read)\\b)|(?: (?:para|pra|a|as|e|no|na|em|sempre|horario))+$")

    private val atEnd = rule(" $AT (?:meu |minha |meus |minhas )?(?:$PAD|$LIST)(?: por favor)? *$")
    private val atStart = rule("^ *$AT (?:meu |minha |meus |minhas )?(?:$PAD|listas?(?: (d[aeo]s? [a-z0-9]+))?)(?: que)?(?= |$)")
    private val lead = rule("^ *(?:(?:ai|para mim|pra mim|por favor|(?:uma |a )?(?:nota|anotacao)|o seguinte|que|dizendo|sobre) )+")
    private val leadOnly = rule("^ *(?:ai|para mim|pra mim|por favor|(?:uma |a )?(?:nota|anotacao)|o seguinte|que|isso|o que eu (?:ditar|falar|disser)|uma coisa|uns itens)(?: (?:para mim|pra mim|por favor|ai|que|o que eu (?:ditar|falar|disser)))* *$")
    private val everything = rule("^ *(?:(?:tod[oa]s )?$MY$PAD|(?:tod[oa]s )?(?:(?:a|as|minha|minhas) )*$LIST|tudo(?: $AT (?:meu |minha |minhas )?(?:$PAD|$LIST))?|(?:tudo )?(?:o )?que (?:eu )?(?:anotei|escrevi|ditei)|tod[oa]s (?:os itens|as notas) $AT (?:minha )?(?:$PAD|$LIST)) *$")
    private val single = rule("^ *(?:(?:a|essa|minha) )?(?:(ultima)(?: nota| anotacao)?|(?:nota|anotacao)(?: (ultima|anterior))?)(?: (?:que diz|que fala|dizendo|sobre|d[aeo]s?))?(?= |$)")
    private val lastItem = rule("^ *o ultimo item *$")

    private val music = rule("listas? de (?:reproducao|musicas?|transmissao)|playlist")
    private val message = rule("^ *(?:uma? |o )?(?:mensagem|email|e mail|zap|whatsapp|texto|poema|historia|resposta|carta)(?= |$)")
    private val agenda = rule("(?:^| )(?:agenda|compromisso|evento|calendario)(?= |$)")
    private val split = Regex(" *[,;] *(?:e +)?| +e +(?=\\S)")

    fun parse(spoken: String, now: LocalDateTime): NoteOrder? {
        val text = Said(spoken)
        if (music.containsMatchIn(text.soft)) return null
        timed(spoken, now)?.let { return it }
        text.take(openWrite)
        ask.find(text.soft)?.let { match ->
            val list = match.groupValues.drop(1).dropLast(1).firstOrNull { it.isNotEmpty() }?.let { said(text, match, it) }
            val opens = opening.containsMatchIn(text.soft)
            return if (!opens) NoteOrder.Read(list) else if (reading.containsMatchIn(match.groupValues.last())) NoteOrder.Read(list, open = true) else NoteOrder.Open(list)
        }
        createList.find(text.soft)?.let { match -> return NoteOrder.Write(match.groups[1]?.let { text.part(it.range) }) }
        if (text.take(erase) != null) return erase(text)
        val generic = write.find(text.soft) == null && create.find(text.soft) == null
        if (text.take(if (!generic) write.takeIf { it.containsMatchIn(text.soft) } ?: create else put) == null) return null
        val place = place(text)
        if (generic && place == null) return null
        if (place == null && (agenda.containsMatchIn(text.soft) || message.containsMatchIn(text.soft))) return null
        if (leadOnly.matches(text.soft)) return NoteOrder.Write(place?.ifEmpty { null })
        text.take(lead)
        return NoteOrder.Write(place?.ifEmpty { null }, tidy(text.original))
    }

    /** "Leia minhas notas todo dia às 8h", "cancele a leitura das notas". */
    private fun timed(spoken: String, now: LocalDateTime): NoteOrder? {
        val text = AppointmentParser.Text(spoken)
        if (whenRead.matches(text.folded)) return NoteOrder.WhenRead
        if (text.take(stopReading) != null) {
            val time = ClockParser.moment(text, now).time
            val match = reads.matchEntire(text.folded) ?: return null
            return NoteOrder.StopReading(match.groups[1]?.let { text.original.substring(it.range) }, time)
        }
        val asked = text.take(plan) != null
        if (!asked && !reading.containsMatchIn(text.folded)) return null
        val at = ClockParser.moment(text, now)
        if (at.time == null && at.days.isEmpty() && !asked) return null
        text.trimTo(loose)
        val match = (if (asked) reads else ask).matchEntire(text.folded) ?: return null
        if (asked && match.value.isBlank()) return null
        val list = match.groups.drop(1).dropLast(if (asked) 0 else 1).firstOrNull { it != null }
        return NoteOrder.ReadAt(list?.let { text.original.substring(it.range) }, at)
    }

    private fun erase(text: Said): NoteOrder? {
        everything.find(text.soft)?.let { match ->
            if (match.value.isBlank()) return null
            val list = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.let { said(text, match, it) }
            return NoteOrder.Erase(list, all = true)
        }
        val place = place(text)
        val list = place?.ifEmpty { null }
        if (place != null && lastItem.matches(text.soft)) return NoteOrder.Erase(list, last = true)
        val note = single.find(text.soft)
        if (note != null) {
            text.take(single)
            val last = note.groupValues.drop(1).any { it.isNotEmpty() }
            return NoteOrder.Erase(list, if (last) null else tidy(text.original), last)
        }
        if (place == null) return null
        return NoteOrder.Erase(list, tidy(text.original.replace(Regex("^ *(?:o|a|os|as) +", RegexOption.IGNORE_CASE), "")))
    }

    /** Tira "na lista de compras" do texto. Vazio quer dizer o bloco de notas, sem lista. */
    private fun place(text: Said): String? {
        val match = atEnd.find(text.soft) ?: atStart.find(text.soft) ?: return null
        val list = match.groups[1]?.let { text.part(it.range) }.orEmpty()
        text.cut(match.range)
        return list
    }

    private fun said(text: Said, match: MatchResult, value: String): String {
        val range = match.groups.drop(1).first { it?.value == value }!!.range
        return text.part(range)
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
