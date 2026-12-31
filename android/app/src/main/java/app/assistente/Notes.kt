package app.assistente

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/** Uma nota independente, com título e corpo. Um dos dois pode ficar vazio. Em uma [list], cada linha é um item; senão, é texto livre. */
data class Note(val id: Long, val title: String, val body: String, val changed: Long, val list: Boolean = false) {
    val lines get() = body.lines().filter { it.isNotBlank() }

    /** O título ou, sem ele, o começo do texto. */
    val name get() = title.ifEmpty { lines.firstOrNull().orEmpty().let { if (it.length > 40) it.take(40).trimEnd() + "…" else it } }

    /** Como chamá-la no meio de uma frase: "nota Viagem", "lista de compras", "lista Convidados". */
    val called get() = if (list && isList(title)) title.replaceFirstChar(Char::lowercase) else "${if (list) "lista" else "nota"} ${name.trimEnd('.')}".trimEnd()

    /** O corpo como aparece fora da edição, com um marcador em cada item. */
    val shown get() = if (list) lines.joinToString("\n") { "• ${it.trim()}" } else body

    companion object {
        /** O título já diz que é uma lista. */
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

    /** Grava uma nota nova ou, com [id], muda a que existe. Sem [list], o tipo fica como estava ou, em uma nova, sai do título. */
    fun put(title: String, body: String, id: Long? = null, list: Boolean? = null): Note = synchronized(LOCK) {
        val now = read()
        val time = maxOf(System.currentTimeMillis(), (now.maxOfOrNull { it.changed } ?: 0) + 1)
        val note = Note(id ?: maxOf(time, (now.maxOfOrNull { it.id } ?: 0) + 1), title.replace(Regex("\\s+"), " ").trim(), body.trimEnd(), time, list ?: now.firstOrNull { it.id == id }?.list ?: Note.isList(title))
        save(now.filter { it.id != note.id } + note)
        return note
    }

    /** Escreve cada texto em uma linha no fim da nota. */
    fun append(note: Note, texts: List<String>): Note = synchronized(LOCK) {
        val now = get(note.id) ?: note
        return put(now.title, (listOf(now.body).filter { it.isNotEmpty() } + texts).joinToString("\n"), now.id)
    }

    /** Segue o texto na mesma linha, como uma frase depois da outra. */
    fun extend(note: Note, text: String): Note = synchronized(LOCK) {
        val now = get(note.id) ?: note
        val before = now.body.trimEnd()
        val dot = if (before.lastOrNull()?.isLetterOrDigit() == true) "." else ""
        return put(now.title, if (before.isEmpty()) text else "$before$dot $text", now.id)
    }

    fun remove(gone: List<Note>): Unit = synchronized(LOCK) {
        val ids = gone.map { it.id }.toSet()
        save(read().filter { it.id !in ids })
    }

    /** As notas com o título que a pessoa disse. "Compras" e "lista de compras" são a mesma. */
    fun titled(said: String): List<Note> {
        val all = all()
        val key = key(said)
        val list = Note.isList(said)
        // "A lista", sem dizer qual: a que está aberta ou, sem nenhuma aberta, todas.
        if (key.isEmpty()) return if (list) all.filter { it.list }.let { lists -> lists.filter { it.id == open }.ifEmpty { lists } } else emptyList()
        if (said == NoteParser.HERE) return listOfNotNull(open?.let(::get) ?: all.firstOrNull())
        val named = all.filter { it.title.isNotEmpty() }
        // Com o mesmo título em uma nota e em uma lista, vale o tipo que a pessoa disse.
        return named.filter { key(it.title) == key }.let { same -> same.filter { it.list == list }.ifEmpty { same } }
            .ifEmpty { if (said == NoteParser.LAST) all.take(1) else named.filter { note -> key.split(' ').all { word -> key(note.title).split(' ').any { NoteEdit.same(it, word) } } } }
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
            // Até a 0.15 não havia o tipo: era lista a que tinha isso no título.
            if (p.size !in 4..5 || id == null) return@mapNotNull null
            val title = unescape(p[2])
            Note(id, title, unescape(p[3]), p[1].toLongOrNull() ?: id, if (p.size == 5) p[4] == "lista" else Note.isList(title))
        }
    }

    private fun save(items: List<Note>) {
        write(file, items)
        version++
    }

    companion object {
        private val LOCK = Any()

        /** A nota aberta na tela, a que a pessoa chama de "essa nota". */
        @Volatile
        var open: Long? = null

        /** A nota que está sendo ditada agora. */
        @Volatile
        var dictating: Long? = null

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
            next.writeText(items.joinToString("") { "${it.id}\t${it.changed}\t${escape(it.title)}\t${escape(it.body)}\t${if (it.list) "lista" else "texto"}\n" })
            check(next.renameTo(file)) { "Notas não gravadas" }
        }

        /** Até a 0.13 havia listas de itens: cada lista vira uma nota com título, e cada anotação solta, uma nota só dela. */
        fun migrate(folder: File): Unit = synchronized(LOCK) {
            val old = File(folder, "notas.tsv")
            if (!old.exists()) return
            val items = old.readLines().map { it.split('\t') }.filter { it.size == 3 && it[0].toLongOrNull() != null }
            val lists = items.filter { it[1].isNotEmpty() }.groupBy { it[1] }
            val notes = items.filter { it[1].isEmpty() }.map { Note(it[0].toLong(), "", it[2], it[0].toLong()) } +
                lists.map { (list, some) -> Note(some[0][0].toLong(), "Lista $list", some.joinToString("\n") { it[2] }, some.last()[0].toLong(), list = true) }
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

        private val SMALL = setOf("o", "a", "os", "as", "de", "do", "da", "dos", "das", "um", "uma", "e", "que", "com", "no", "na", "sobre")
        private val KINDS = setOf("lista", "listas", "nota", "anotacao")
    }
}

/** Pedidos ao bloco de notas. [note] é o título dito, ou [NoteParser.LAST]; nulo quando a pessoa não falou de nenhuma. */
sealed interface NoteOrder {
    /** Sem [text], ele pede para ditar. Com [new], cria a nota, ou uma lista com [list]; senão, continua a que tiver esse título. */
    data class Write(val note: String? = null, val text: String? = null, val new: Boolean = false, val list: Boolean = false) : NoteOrder
    data class Read(val note: String? = null, val open: Boolean = false) : NoteOrder
    /** Só os títulos. */
    data object Titles : NoteOrder

    /** Ler sempre na hora marcada. Sem hora em [at], ele pergunta. */
    data class ReadAt(val note: String?, val at: ClockOrder.Alarm) : NoteOrder

    /** Sem [note] nem [time], vale para todos os horários marcados. */
    data class StopReading(val note: String? = null, val time: LocalTime? = null) : NoteOrder
    data object WhenRead : NoteOrder

    /** Pôr e tirar itens de uma lista no mesmo pedido. Um passo vazio ainda precisa ser perguntado. */
    data class Edit(val note: String, val steps: List<NoteParser.Step>) : NoteOrder

    /** Falou de uma nota sem dizer o que fazer. */
    data object Unclear : NoteOrder
    data class Open(val note: String? = null) : NoteOrder

    /**
     * Com [text], só isso; com [line], só essa linha (-1 é a última); com [clear], todo o texto, mas a nota fica. Com [all], todas as notas.
     * Sem [note], procura [text] em todas.
     */
    data class Erase(
        val note: String? = null, val text: String? = null, val line: Int? = null, val clear: Boolean = false, val all: Boolean = false,
    ) : NoteOrder
}

/** Entende pedidos ao bloco de notas. Trabalha no texto original para não perder vírgulas, números e maiúsculas do que foi ditado. */
object NoteParser {
    /** A nota mudada por último. */
    const val LAST = "última"

    /** "Essa nota": a que está aberta ou, sem nenhuma aberta, a última. */
    const val HERE = "essa"

    /** A lista mudada por último. */
    const val RECENT = "lista recente"
    private val BRAZIL = Locale.forLanguageTag("pt-BR")

    /** Entre as palavras pode haver pontuação, que chega aqui como espaço. */
    private fun rule(pattern: String) = Regex(pattern.replace(Regex(" (?![*?+])"), " +"))

    private const val PLEASE = "^ *(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?(?:(?:eu |voce )?(?:pode |consegue |poderia |quero que voce |quero |queria |preciso |vou |gostaria de )?)?(?:me )?"
    private const val PAD = "(?:(?:bloco|bloquinho|caderno) de (?:notas|anotacoes)|bloquinho|notas|anotacoes|(?:itens|coisas) (?:registrad[oa]s|anotad[oa]s))"
    private const val MY = "(?:(?:o|a|os|as|essa|esta) )?(?:meu |minha |meus |minhas )?"
    private const val AT = "(?:no|na|nos|nas|em|ao|a|aos|as|para o|para a|pra|pro|do|da|dos|das|dentro da|nessa)"
    private const val IN = "(?:na|nessa|nesta|em|para a|pra|dentro da)"

    /** "Chamada Viagem", "com o título Viagem", "da viagem". */
    private const val LINK = "(?:chamad[oa]|intitulad[oa]|com (?:o )?(?:titulo|nome)(?: de)?|(?:de|do) titulo|que (?:fala|diz)(?: (?:de|do|da|sobre))?|que (?:se )?chama|de nome|d[aeo]s?|sobre(?: [ao]s?)?)"
    private const val TITLE = "((?!(?:que|e|ou|para|pra|por favor|em voz|fiscal|fiscais|promissoria|de credito)\\b)[a-z0-9]+(?: [a-z0-9]+){0,6}?)"
    private const val COUNT = "(?:um|dois|tres|quatro|cinco|seis|sete|oito|nove|dez)"
    private const val LIST = "(listas?(?: d[aeo]s? [a-z0-9]+(?: (?!(?:que|e|com|para|pra)\\b)[a-z0-9]+){0,3}?)?)"

    /** Uma nota só. Três grupos: a última, o título ou a lista. */
    private const val ONE = "(?:(ultima) (?:nota|anotacao)|(?:nota|anotacao) (?:$LINK )?$TITLE|$LIST)"

    private val write = rule("$PLEASE(?:anot[ae]r?|escrev[ae]r?|escrever|registr[ae]r?|dit[ae]r?)(?= |$)")
    private val put = rule("$PLEASE(?:colo(?:ca|car|que)|adicion[ae]r?|bot[ae]r?|acrescent[ae]r?|inclu(?:i|ir|a)|poe|por|ponha)(?= |$)")
    private const val DROP = "(?:apag(?:a|ue|ar|asse)|delet(?:a|e|ar|asse)|exclu(?:i|a|ir|isse)|remov(?:a|e|er|esse)|(?:re)?tir(?:a|e|ar|asse)|risc(?:a|ar|asse)|risque" +
        "|elimin(?:a|e|ar|asse)|limp(?:a|e|ar|asse)|esvazi(?:a|e|ar|asse)|descart(?:a|e|ar|asse)|cort(?:a|e|ar|asse)|jog(?:a|ue|ar) fora)"
    private const val WANT = "(?:(?:eu )?(?:quero|queria|preciso|gostaria|tem como|da pra|da para)(?: de)?(?: que)?(?: (?:voce|tu))? )?"
    /** Quem se corrige às vezes repete o verbo: "remova, apague o leite". */
    private const val AGAIN = "(?: (?:apag(?:a|ue|ar)|remov(?:a|e|er)|delet(?:a|e|ar)|exclu(?:i|a|ir)))*"
    private val erase = rule("$PLEASE$WANT$DROP$AGAIN(?= |$)")
    private val clearing = rule("$PLEASE$WANT(?:limp|esvazi)")
    private val unwanted = rule("$PLEASE(?:nao (?:quero|preciso|vou querer) mais) (?:d[ae] )?(?=$MY(?:nota|anotacao|lista)(?: |$))")
    private val polite = rule("(?: (?:por favor|(?:pra|para) mim|jarvis|obrigad[oa]|agora|ta bom|ok))+ *$")

    /** "Na nota compras, apague o leite", "abra a nota compras e apague o leite". */
    private val before = rule("^ *(?:(?:abr[ae]|abrir|acess[ae]r?|va em|vai em|na|no|da|do|em) )$MY(?:$PAD|$ONE|nota) (?:e )?(?=$DROP(?: |$))")
    private const val ADD = "(?:adicion[ae]r?|acrescent[ae]r?|inclu(?:i|ir|a))"

    /** "Na lista de compras, adicione o leite." */
    private val beforePut = rule("^ *(?:(?:abr[ae]|abrir|va em|vai em|na|no|em) )$MY$ONE (?:e )?(?=(?:$ADD|colo(?:ca|que)|bot[ae]|anot[ae]|escrev[ae]|ponha|poe)(?: |$))")
    private val add = rule("$PLEASE$ADD(?= |$)")
    private val vague = rule("^ *(?:(?:um|uns|umas|mais|alguns|algumas|outros?|outras?|novos?|novas?|os|as) )*(?:item|itens|coisas?|produtos?)(?: nov[oa]s?)? *$")
    private const val MAKE = "(?:cri(?:a|e|ar)|fa(?:z|ca|zer)|tom[ae]r?|comec(?:a|e|ar)|inici[ae]r?|adicion[ae]r?)"
    private val create = rule("$PLEASE(?:$MAKE (?:a )?|abr(?:a|e|ir) (?=uma |nova ))?(?:uma )?(?:nova )?(?:nota|anotacao)(?: nova)?(?: (?:(?:de|em|com) )?texto(?: livre)?(?= *$| (?:$LINK|dizendo) )| livre)?(?= |$)")
    private val createList = rule(
        "$PLEASE(?:(?:$MAKE|abr(?:a|e|ir)(?= uma | nova ))(?: (?:para|pra) mim)? (?:uma |a )?(?:nova )?|(?:uma )?nova )" +
            "(?:(?:nota|anotacao) (?:(?:em|de|tipo|como|no) )?(?:formato (?:de )?)?)?listas?(?: nova)?(?: vazia| em branco)?(?: (?:para|pra) mim)?(?= |$)",
    )
    private val named = rule("^ *(?:chamad[oa]|intitulad[oa]|com (?:o )?(?:titulo|nome)(?: de)?|que (?:se )?chama|de nome)(?= )")
    private val about = rule("^ *(?:d[aeo]s?|para|pra|pro|sobre) ")
    private val listBody = rule("(?:^| )(?:(?:e )?(?:com|dizendo|escrito|que tem)(?: (?:os|as|estes|esses) (?:itens|nomes|coisas))?|e (?:anot[ae]|escrev[ae]|coloc[ae]|coloque|adicion[ae])(?: nela)?)(?= )")

    /** "Lista chamada Convidados" e "lista Convidados" passam a "lista de Convidados". */
    private val listNamed = Regex("\\b(listas?) (?:chamad[oa]|intitulad[oa]|com (?:o )?(?:t[ií]tulo|nome)(?: de)?|que (?:se )?chama|de nome) +", RegexOption.IGNORE_CASE)
    private val listWord = Regex("^listas? (?:d[aeo]s? )?", RegexOption.IGNORE_CASE)

    /** "Na lista mercado, adicione o leite" passa a "na lista de mercado". */
    private val listFirst = Regex("^(\\s*(?:na|no|em|nessa) (?:minha )?listas?) +(?!d[aeo]s? )(?=[^,:]+?,? +(?:e )?(?:adicion|acrescent|inclu|coloc|coloq|bot[ae]|anot|escrev|ponha|põe)[a-z]* )", RegexOption.IGNORE_CASE)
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
    private val askLast = rule("$PLEASE(?:$read|abr[ae]|abrir) (?:a |essa |esta )?(?:minha )?(?:nota|anotacao)(?: aberta)? *$")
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
    private val fromEnd = rule(" (?:da|do|das|dos|de|na|no|nas|dessa|desta|nessa|nesta|que (?:esta|ta|tem) (?:na|no|nessa)) $MY(?:$PAD|$ONE) *$")
    private val fromHere = rule(" (?:(?:da|na|dessa|desta|nessa|nesta|que (?:esta|ta|tem) (?:na|nessa)) (?:minha |mesma )?(?:nota|anotacao|lista)|daqui|dai|ali) *$")
    private val inHere = rule(" (?:na|nessa|nesta) (?:minha |mesma )?(?:nota|anotacao) *$")
    private val fromStart = rule("^ *(?:da|do|das|dos|de|na|no|nas|dessa|desta|nessa|nesta) $MY(?:(ultima) (?:nota|anotacao)|(?:nota|anotacao) (?:$LINK )?(?=[a-z0-9])|(?=lista ))")
    private val fromPad = rule("^ *(?:da|do|das|dos|de|na|no|nas|dessa|desta|nessa|nesta) $MY(?:($PAD)|(?:nota|anotacao)(?= (?:o|a|os|as) )) (?=[a-z0-9])")
    private val padStart = rule("^ *$AT $MY$PAD(?: que)?(?= |$)")
    private val lastStart = rule("^ *$IN (?:minha )?ultima (?:nota|anotacao)(?: que)?(?= |$)")
    private val listStart = rule("^ *$AT $MY(listas?(?: d[aeo]s? [a-z0-9]+)?)(?: que)?(?= |$)")
    private val noteStart = rule("^ *$IN $MY(?:nota|anotacao) (?:$LINK )?(?=[a-z0-9])")
    private val lead = rule("^ *(?:(?:ai|para mim|pra mim|por favor|(?:uma |a )?(?:nota|anotacao)|o seguinte|que|dizendo|sobre) )+")
    private val leadOnly = rule("^ *(?:ai|para mim|pra mim|por favor|(?:uma |a )?(?:nota|anotacao)|o seguinte|que|isso|o que eu (?:ditar|falar|disser)|uma coisa|uns itens)(?: (?:para mim|pra mim|por favor|ai|que|o que eu (?:ditar|falar|disser)))* *$")
    private val everything = rule("^ *(?:(?:tod[oa]s )?$MY$PAD|tudo(?: $AT $MY$PAD)?|(?:tudo )(?:o )?que (?:eu )?(?:anotei|escrevi|ditei)|tod[oa]s (?:os itens|as notas) $AT $MY$PAD) *$")
    private val justNow = rule("^ *(?:o )?que (?:eu )?(?:acabei de )?(?:anotei|escrevi|ditei|anotar|escrever|ditar) *$")
    private val contents = rule("^ *(?:tudo(?: (?:o )?que (?:esta|ta|tem|foi)(?: (?:escrito|anotado))?)?|(?:todo )?o (?:texto|conteudo|corpo)(?: todo| inteiro)?|tod[oa]s (?:os|as) (?:itens|linhas|coisas)) *$")
    private val whole = rule("^ *$MY(?:toda (?:a )?)?$ONE *$")
    private val bareLast = rule("^ *(?:a )?ultima *$")
    private val bare = rule("^ *(?:(?:o|a|essa|esta|minha) )?(?:minha |mesma )?(?:nota|anotacao)(?: (?:toda|inteira|aberta))? *$")
    private const val PIECE = "(?:item|itens|linha|frase|palavra|parte|trecho|texto|produto|coisa|negocio|registro)"
    private val ordinal = rule("^ *(?:(?:o|a) )?(?:(primeir|segund|terceir|quart|quint|sext|setim|oitav|non|decim|penultim|ultim)[oa] $PIECE|$PIECE (?:numero )?([0-9]{1,2}|$COUNT)) *$")
    private val piece = rule("^ *(?:(?:o|a|os|as|ess[ea]) )?(?:$PIECE )(?:(?:que (?:fala|diz|tem|esta escrito|ta escrito)|escrit[oa]|chamad[oa]|onde (?:diz|fala|tem))(?: (?:de|do|da|sobre))? |(?:d[aeo]s?|sobre|com) )?(?=[a-z0-9])")
    private val that = rule("^ *(?:isso|isto|ess[ea]|aquilo|ess[ea] $PIECE) *$")

    private val music = rule("listas? de (?:reproducao|musicas?|transmissao)|playlist")
    private val message = rule("^ *(?:uma? |o )?(?:mensagem|email|e mail|zap|whatsapp|texto|poema|historia|resposta|carta)(?= |$)")
    private val agenda = rule("(?:^| )(?:agenda|compromisso|evento|calendario)(?= |$)")
    private val split = Regex(" *[,;] *(?:e +)?| +e +(?=\\S)")

    /** [titles] são os títulos que existem: ajudam a saber onde um deles acaba. */
    fun parse(said: String, now: LocalDateTime, titles: List<String> = emptyList()): NoteOrder? {
        if (music.containsMatchIn(Said(said).soft)) return null
        Said(said).let { if (it.take(createList) != null) return createList(it) }
        edit(said, titles)?.let { return it }
        val spoken = listNames(said, titles)
        val text = Said(spoken)
        val known = titles.map(Notes::key).toSet()
        val one = askOne.find(text.soft)?.let { match -> one(match) { text.part(it) } to match }
        removal(spoken, titles)?.let { return it }
        // "Leia a nota Reunião das 10h" é um título, não um horário para ler.
        if (one == null || Notes.key(one.first) !in known) timed(spoken, now)?.let { return it }
        if (this.titles.matches(text.soft)) return NoteOrder.Titles
        text.take(openWrite)
        val opens = opening.containsMatchIn(text.soft)
        ask.find(text.soft)?.let { return reading(null, opens, it) }
        if (askLast.matches(text.soft)) return if (opens) NoteOrder.Open(HERE) else NoteOrder.Read(HERE)
        if (text.take(create) != null) return create(text)
        beforePut.find(text.soft)?.let { match ->
            val note = one(match) { text.part(it) }
            text.cut(match.range)
            if (text.take(write) == null) text.take(put)
            return NoteOrder.Write(note, content(text))
        }
        one?.let { (name, match) -> return reading(name, opens, match) }
        val writes = text.take(write) != null
        if (!writes && text.take(put) == null) return null
        val place = place(text, titles)
        if (!writes && place == null) return null
        if (place == null && (agenda.containsMatchIn(text.soft) || message.containsMatchIn(text.soft))) return null
        val note = place?.ifEmpty { null }
        return NoteOrder.Write(note, content(text))
    }

    /** O que escrever, ou nulo se a pessoa ainda vai ditar: "adicione itens". */
    private fun content(text: Said): String? {
        if (text.soft.isBlank() || leadOnly.matches(text.soft) || vague.matches(text.soft)) return null
        text.take(lead)
        return tidy(text.original)
    }

    /** "Adicione feijão", sem dizer onde: vai para a lista em uso. Só vale se nada mais entendeu o pedido. */
    fun looseAdd(spoken: String): NoteOrder.Write? {
        val text = Said(spoken)
        text.take(polite)
        if (text.take(add) == null || agenda.containsMatchIn(text.soft) || message.containsMatchIn(text.soft) || elsewhere.containsMatchIn(text.soft)) return null
        return NoteOrder.Write(RECENT, content(text))
    }

    private val elsewhere = rule("(?:^| )(?:favoritos?|contatos?|fila|musicas?|playlist|spotify|alarme|despertador|timer|minutos?|volume|lembrete)(?= |$)")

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

    private fun listNames(said: String, titles: List<String>): String {
        val spoken = said.replace(listNamed, "$1 de ").replace(listFirst, "$1 de ")
        val soft = Said(spoken)
        val at = Regex("(?:^| )listas? +").findAll(soft.soft).firstOrNull { known(soft, it.range.last + 1, titles + titles.map { title -> title.replace(listWord, "") }) != null } ?: return spoken
        return soft.original.replaceRange(at.range.last..at.range.last, " de ")
    }

    /** O que vem depois de "crie uma lista": o nome, os itens, os dois ou nada. */
    private fun createList(text: Said): NoteOrder {
        if (text.soft.isBlank() || leadOnly.matches(text.soft)) return NoteOrder.Write(new = true, list = true)
        val named = text.take(named) != null
        // "De compras" faz parte do nome: "lista de compras".
        val prefix = if (!named && about.containsMatchIn(text.soft)) "Lista " else ""
        val at = listOfNotNull(listBody.find(text.soft)?.range, Regex("[:;,]").find(text.original)?.range).minByOrNull { it.first }
        val title = tidy(if (at == null) text.original else text.original.substring(0, at.first))
        val items = at?.let { tidy(text.original.substring(it.last + 1)) }
        return NoteOrder.Write(title?.let { if (prefix.isEmpty()) it else prefix + it.replaceFirstChar(Char::lowercase) }, items, new = true, list = true)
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

    /** Pedidos para apagar que falam de notas. */
    private fun removal(spoken: String, titles: List<String>): NoteOrder? {
        val text = Said(spoken)
        text.take(polite)
        if (stopReading.containsMatchIn(text.soft)) return null
        if (text.take(unwanted) != null) {
            return if (bare.matches(text.soft)) NoteOrder.Erase(HERE) else whole.find(text.soft)?.let { match -> NoteOrder.Erase(one(match) { text.part(it) }) }
        }
        val place = before.find(text.soft)?.let { match ->
            val pad = Regex("$PAD ").containsMatchIn(match.value) && match.groups.drop(1).all { it == null }
            val name = if (match.groups.drop(1).any { it != null }) one(match) { text.part(it) } else if (pad) "" else HERE
            text.cut(match.range)
            name
        }
        val clears = clearing.containsMatchIn(text.soft)
        if (text.take(erase) == null) return null
        if (place != null) return if (text.soft.isBlank()) null else cut(place.ifEmpty { null }, text)
        return erase(text, clears, titles)
    }

    private fun erase(text: Said, clears: Boolean, titles: List<String>): NoteOrder? {
        if (text.soft.isBlank() || agenda.containsMatchIn(text.soft)) return null
        if (everything.matches(text.soft)) return NoteOrder.Erase(all = true)
        if (bareLast.matches(text.soft)) return NoteOrder.Erase(LAST)
        if (justNow.matches(text.soft)) return NoteOrder.Erase(LAST, line = -1)
        if (bare.matches(text.soft)) return NoteOrder.Erase(HERE, clear = clears)
        // "Da nota compras o leite": o lugar veio antes.
        start(text, titles)?.let { return cut(it, text) }
        if (text.take(fromPad) != null) return cut(null, text)
        whole.find(text.soft)?.let { match -> return NoteOrder.Erase(one(match) { text.part(it) }, clear = clears) }
        // Com vários "de", vale o maior título que existe: "leite da nota compras da casa".
        fromEnd.find(text.soft)?.let { match ->
            val note = if (match.groups.drop(1).all { it == null }) null else one(match) { text.part(it) }
            text.cut(match.range)
            return cut(note, text)
        }
        if (text.take(fromHere) != null) return cut(HERE, text)
        return null
    }

    /** O título em "da nota compras o leite". Só vale se sobrar o que apagar. */
    private fun start(text: Said, titles: List<String>): String? {
        val match = fromStart.find(text.soft) ?: return null
        val from = match.range.last + 1
        if (match.groups[1] != null) return LAST.also { text.cut(match.range) }
        val article = Regex(" +(?=(?:o|a|os|as|tudo|primeir[oa]|ultim[oa]|item|palavra|linha) )| +(?=tudo *$)").find(text.soft, from)
        val range = known(text, from, titles) ?: from until (article?.range?.first ?: Regex("[,:]").find(text.original, from)?.range?.first ?: return null)
        if (range.isEmpty() || text.soft.substring(range.last + 1).isBlank()) return null
        val name = tidy(text.part(range))
        text.cut(0..range.last)
        return name
    }

    /** O que apagar dentro de [note]: uma linha pelo número, tudo ou o que foi dito. */
    private fun cut(note: String?, text: Said): NoteOrder? {
        if (contents.matches(text.soft)) return if (note == null) NoteOrder.Erase(all = true) else NoteOrder.Erase(note, clear = true)
        if (that.matches(text.soft)) return NoteOrder.Erase(note ?: HERE, line = -1)
        ordinal.find(text.soft)?.let { match ->
            val (name, number) = match.destructured
            val at = if (name.isEmpty()) ClockParser.number(number) else when (name) {
                "ultim" -> -1
                "penultim" -> -2
                else -> ORDINALS.indexOf(name) + 1
            }
            if (at != null && at != 0) return NoteOrder.Erase(note ?: HERE, line = at)
        }
        text.take(piece)
        val said = tidy(without(text.original)) ?: return null
        return NoteOrder.Erase(note, said)
    }

    /** "Apague o leite", sem dizer que é de uma nota: só vale se nada mais entendeu o pedido. */
    fun looseErase(spoken: String): NoteOrder.Erase? {
        val text = Said(spoken)
        text.take(polite)
        if (text.take(erase) == null || text.soft.isBlank() || agenda.containsMatchIn(text.soft)) return null
        return cut(null, text) as? NoteOrder.Erase
    }

    private val ORDINALS = listOf("primeir", "segund", "terceir", "quart", "quint", "sext", "setim", "oitav", "non", "decim")
    private val undo = Regex(
        "(?:nao |opa |ops )?(?:apag\\w+|tir[ae]|remov[ae]|delet[ae]|exclu[ai]|desfa[cz]\\w*|risca|cancel[ae])(?: (?:isso|ess[ea]|est[ea]|(?:o|a) ultim[oa]|o que eu (?:disse|falei)|ess[ea] ultim[oa]))(?: $PIECE)?(?: (?:ai|por favor))?",
    )

    /** No meio de um ditado, "apague isso" tira a última frase em vez de ser escrito. */
    fun undoes(spoken: String) = undo.matches(AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim())

    private fun without(text: String) = text.replace(Regex("^ *(?:o|a|os|as) +", RegexOption.IGNORE_CASE), "")

    /** Tira "na nota Viagem" do texto. Vazio quer dizer o bloco de notas, sem dizer qual. */
    private fun place(text: Said, titles: List<String>): String? {
        inHere.find(text.soft)?.let { match ->
            text.cut(match.range)
            return HERE
        }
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
    fun items(text: String): List<String> = text.split(split).mapNotNull { one -> tidy(one)?.let { tidy(it.replace(spokenAdd, "")) } }

    /** "E leite", "adicione leite": no ditado de uma lista, só "leite" é o item. */
    private val spokenAdd = Regex("^(?:(?:e|também|adicion[ae]r?|acrescent[ae]r?|inclu[ia]|coloque) +)+(?=\\S)", RegexOption.IGNORE_CASE)

    /** Um pedaço do que foi dito para uma lista: itens que entram ou, com [drop], um que sai. */
    data class Step(val drop: Boolean, val text: String)

    // Verbos como "tirar" e "cortar" podem ser uma tarefa da lista.
    private val stepVerb = Regex(
        "(?:^|(?<= ))(?<!nao )(?:(?:e|opa|ops|mas|agora) +)*(?:(remova|remove|apague|apaga|exclua|delete|retire)|(?:adicion[ae]|acrescent[ae]|inclu[ai]|coloque|coloca))(?: +|$)",
    )
    private val fromList = Regex(" +(?:d[ae]|dess[ae]|dest[ae]) lista(?: .*)?$")

    /** Em "uva, maçã, remova a uva", os itens e a correção vêm na mesma frase, em qualquer ordem. */
    fun steps(spoken: String): List<Step> {
        val folded = AppointmentParser.fold(spoken)
        val verbs = stepVerb.findAll(folded).toList()
        val starts = listOf(0) + verbs.map { it.range.last + 1 }
        val ends = verbs.map { it.range.first } + spoken.length
        return starts.zip(ends).mapIndexedNotNull { i, (from, to) ->
            val drop = i > 0 && verbs[i - 1].groups[1] != null
            val text = spoken.substring(from, maxOf(from, to)).trim(' ', ',', '.', ';')
            if (drop) Step(true, text.take(fromList.find(AppointmentParser.fold(text))?.range?.first ?: text.length)) else if (text.isEmpty()) null else Step(false, text)
        }
    }

    private val please = rule(PLEASE)
    private val mention = rule("(?:^| )(?:(?:n|d|ness|dess|nest|dest)a|(?:em|para|pra) a) (?:minha )?listas?(?= |$)")
    private val mentionLink = Regex(" +(?:(?:d[aeo]s?|chamad[ao]) +)?")

    /** Tira "na lista mercado" de [text] e devolve o título; nulo, não falou de lista. Com [guess], aceita um título que não existe. */
    private fun mentioned(text: Said, titles: List<String>, guess: Boolean = false): String? {
        for (match in mention.findAll(text.soft).toList()) {
            val from = match.range.last + 1
            val start = mentionLink.matchAt(text.soft, from)?.range?.last?.plus(1) ?: from
            val name = known(text, start, titles + titles.map { it.replace(listWord, "") } + titles.map(Notes::key))
            if (name != null) {
                val title = "lista " + text.part(name)
                text.cut(match.range.first..name.last)
                return title
            }
            val rest = text.soft.substring(from)
            if (rest.isBlank() || stepVerb.matchAt(rest.trimStart(), 0) != null) {
                text.cut(match.range)
                return RECENT
            }
            if (!guess) continue
            // O título vai até o próximo verbo.
            val end = stepVerb.find(text.soft, start)?.range?.first ?: text.soft.length
            val title = "lista " + text.part(start until end)
            text.cut(match.range.first until end)
            return title
        }
        return null
    }

    /** "Na lista mercado, adicione leite e remova os ovos": quem se corrige pode começar por qualquer um dos dois. */
    private fun edit(said: String, titles: List<String>): NoteOrder.Edit? {
        val text = Said(said)
        text.take(polite)
        if (listOf(agenda, message, elsewhere).any { it.containsMatchIn(text.soft) }) return null
        val place = mentioned(text, titles, guess = true)
        text.take(please)
        val spoken = plain(text.original.trim(' ', ',', '.'))
        if (stepVerb.matchAt(AppointmentParser.fold(spoken), 0) == null) return null
        val steps = steps(spoken)
        val bare = place != null && steps == listOf(Step(true, ""))
        if (!bare && (steps.none { it.drop } || steps.all { it.drop })) return null
        return NoteOrder.Edit(place ?: RECENT, steps.filterNot { !it.drop && (leadOnly.matches(it.text.lowercase()) || vague.matches(it.text.lowercase())) })
    }

    private val wish = Regex("^(?:adicionar|acrescentar|incluir|colocar|remover|apagar|excluir|retirar|tirar) ", RegexOption.IGNORE_CASE)
    private val wishes = listOf(
        "adicionar" to "adicione", "acrescentar" to "acrescente", "incluir" to "inclua", "colocar" to "coloque",
        "remover" to "remova", "apagar" to "apague", "excluir" to "exclua", "retirar" to "retire", "tirar" to "retire",
    )

    /** "Quero adicionar café e remover o leite" vira ordem. "Adicione lavar louça e tirar o lixo" fica como está: são tarefas. */
    private fun plain(spoken: String): String {
        val start = spoken.replace(Regex("(^| e )(?:tire|tira|retira) ", RegexOption.IGNORE_CASE), "$1retire ")
        if (!wish.containsMatchIn(start)) return start
        return wishes.fold(start) { text, (from, to) -> text.replace(Regex("(^| e )$from ", RegexOption.IGNORE_CASE), "$1$to ") }
    }

    // Aqui o verbo só vale se o item existir: "tirar o lixo" pode ser uma tarefa.
    private val maybeDrop = Regex("^ *(?:remover|retir(?:a|ar)|tir(?:e|a|ar)|apagar|exclu(?:i|ir)|risc(?:a|ar)|risque|cort(?:a|e|ar)) +")

    /** O que foi dito no ditado de [note]. */
    fun dictated(note: Note?, spoken: String, titles: List<String>): List<Step> {
        val text = Said(spoken)
        if (mentioned(text, titles) != null) steps(text.original.trim(' ', ',', '.')).let { if (it.any(Step::drop)) return it }
        val item = maybeDrop.find(AppointmentParser.fold(spoken))?.let { spoken.substring(it.range.last + 1) }
        if (note != null && item != null && NoteEdit.find(note, item).any { it.sure }) return listOf(Step(true, item))
        return steps(spoken)
    }

    /** O que tirar da lista: o texto dito ou o número do item. */
    fun dropped(text: String): NoteOrder.Erase? = looseErase("remova $text")

    /** Fala de uma nota que existe, mas não diz o que fazer: "e leite da lista mercado". */
    fun mentions(spoken: String, titles: List<String>): Boolean {
        val soft = Said(spoken).soft.trim().replace(Regex(" +"), " ")
        val place = Regex("(?:^| )(?:d[ao]|n[ao]|a|o|ess[ea]|dess[ea]|ness[ea]) (?:minha )?(?:lista|nota)(?: d[aeo])? (.+)$").find(soft)?.groupValues?.get(1) ?: return false
        return titles.any { title -> Notes.key(title).let { it.isNotEmpty() && "${Notes.key(place)} ".startsWith("$it ") } }
    }

    fun capital(text: String) = text.replaceFirstChar { it.titlecase(BRAZIL) }

    /** A primeira letra maiúscula, sem a pontuação solta das pontas. */
    fun tidy(text: String): String? = text.trim(' ', ',', ':', ';', '.', '-').let(::capital).ifEmpty { null }

    private val done = Regex(
        "(?:(?:e )?(?:pronto|terminei|acabou|acabei|fim|e so|so|encerr\\w+|finaliz\\w+|pode (?:parar|encerrar|fechar)|para de anotar|por enquanto e so|mais nada|e isso))(?: (?:isso|obrigad[oa]|valeu|por hoje|mesmo|jarvis|por enquanto))*",
    )

    /** Fim de ditado que não precisa esperar o silêncio. */
    fun surelyEnds(spoken: String) = AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim() in setOf("pronto", "terminei", "acabei", "so isso", "e so isso")

    fun endsDictation(spoken: String) = CommandParser.endsConversation(spoken) ||
        done.matches(AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim())

    private val keep = Regex("\\b(?:nao|nunca|deix\\w+|esque\\w+|nada|nem|negativo|pare|mant[eh]\\w*|cancel\\w*)\\b")
    private val yes = Regex("\\b(?:sim|pode|isso|confirm\\w*|ok|okay|claro|certo|perfeito|beleza|positivo|exat\\w+|apag\\w+|remov\\w+|tir[ae]\\w*|delet\\w+|exclu\\w+|aham|uhum|certeza|quero|manda)\\b")

    /** Verdadeiro só com um sim claro; na dúvida, "não" vence. */
    fun confirmsErase(spoken: String): Boolean? {
        val folded = AppointmentParser.fold(spoken)
        return if (keep.containsMatchIn(folded)) false else if (yes.containsMatchIn(folded)) true else null
    }

    private val entire = Regex("\\b(?:inteir\\w+|tod[oa]|tudo|linha|frase|item)\\b")
    private val only = Regex("\\b(?:so|somente|apenas|palavra)\\b")

    /** Resposta a "só isso ou a frase inteira?": verdadeiro para a frase inteira. */
    fun wantsWhole(spoken: String, said: String): Boolean? {
        val folded = AppointmentParser.fold(spoken)
        return if (entire.containsMatchIn(folded)) true else if (only.containsMatchIn(folded) || AppointmentParser.fold(said) in folded) false else null
    }

    fun refuses(spoken: String) = keep.containsMatchIn(AppointmentParser.fold(spoken))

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
