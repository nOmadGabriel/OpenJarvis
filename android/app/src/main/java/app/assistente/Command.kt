package app.assistente

import java.time.LocalDate
import java.time.LocalDateTime

sealed interface Command {
    data class Schedule(val draft: Draft) : Command
    data class Reschedule(val change: Change) : Command
    data class Note(val order: NoteOrder) : Command
    /** [whole] inclui o que já passou no dia. */
    data class ReadDay(val date: LocalDate, val whole: Boolean = false) : Command
    data object NextAppointment : Command
    data class Clock(val order: ClockOrder) : Command
    data class Volume(val order: VolumeOrder) : Command
    data class OpenApp(val name: String) : Command
    data class Search(val question: String) : Command
    /** Quer pesquisar, mas ainda não disse o quê. */
    data object Topic : Command
    /** Talvez seja uma pesquisa: vale perguntar antes. */
    data class Doubt(val text: String) : Command
    data object Greeting : Command
    /** [song] e [artist] só vêm quando a pessoa disse o que é: "a música X", "da banda Y". */
    data class Play(val query: String, val song: String? = null, val artist: String? = null) : Command
    data object Resume : Command
    data object Pause : Command
    data object Next : Command
    data object Previous : Command
    data object WhatIsPlaying : Command
    data object Time : Command
    data object Date : Command
    data object Name : Command
    data object Cancel : Command
    data class Unknown(val text: String) : Command
}

/** Reconhece comandos simples sem usar modelo de IA, para responder na hora. */
object CommandParser {
    private const val MUSIC = "(?:(?: (?:a|o|essa|esta))? (?:musica|faixa|som|spotify|cancao))?"

    private val prefix = Regex("^(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?")
    private val suffix = Regex("(?: (?:por favor|jarvis))+$")

    private val exact = listOf(
        Regex("(?:cancela|cancelar|cancele|deixa pra la|deixa para la|nada|esquece|esqueca)") to Command.Cancel,
        Regex("(?:pausa|pausar|pause|para|parar|pare)$MUSIC") to Command.Pause,
        Regex("(?:proxima|pula|pular|pule|avanca|avancar|avance|passa|passar|passe)$MUSIC") to Command.Next,
        Regex("(?:(?:volta|voltar|volte)$MUSIC|(?:musica |faixa )?anterior)") to Command.Previous,
        Regex(
            "(?:(?:continua|continuar|continue|retoma|retomar|retome|despausa|toca|tocar|toque)$MUSIC" +
                "|(?:da |de )?play)",
        ) to Command.Resume,
        Regex(
            "(?:que musica (?:e|esta tocando|ta tocando).*|qual (?:e )?(?:o nome d)?(?:a |essa |esta )musica.*" +
                "|(?:o )?que (?:esta|ta) tocando.*|quem (?:esta|ta) cantando.*|quem canta(?: (?:essa|esta|isso|aqui).*)?)",
        ) to Command.WhatIsPlaying,
        Regex("(?:que horas sao(?: agora| ai)?|(?:me )?(?:diz|diga|fala|fale) (?:as|a) horas?.*|horas)") to Command.Time,
        Regex("(?:que dia (?:da semana )?(?:e )?(?:hoje|mesmo)?(?: hoje| mesmo)?|(?:qual (?:e )?(?:a )?|que )data(?: e| de)?(?: hoje)?)") to Command.Date,
        Regex("(?:(?:qual (?:e )?(?:o )?)?seu nome|como voce se chama|quem e voce)") to Command.Name,
    )
    private val open = Regex(
        "(?:abr(?:a|e|ir)|acess(?:a|e|ar)|entr(?:a|e|ar) (?:no|na|em)|inici(?:a|e|ar))(?: ai)? (?:(?:o|a|os|as|meu|minha) )?" +
            "(?:(?:app|aplicativo|programa) (?:(?:do|da|de|dos|das|o|a) )?)?(.+?)(?: (?:pra|para) mim)?",
    )
    private val play = Regex(
        "(?:(?:abr(?:a|e|ir)|entr(?:a|e|ar) (?:no|em)) (?:o )?spotify e )?(?:toca|tocar|toque|coloca|colocar|coloque|bota|botar|bote|poe|ponha|reproduz|reproduzir|reproduza" +
            "|quero ouvir|quero escutar) (?:(?:no|pelo) spotify )?(.+?)(?: (?:(?:no|pelo|do) spotify|(?:pra|para) mim))*",
    )
    private val spotify = Regex("(?:(?:me|pode|voce) )*(?:pesquis|procur|busc|busqu)\\w* (?=.*\\bspotify\\b)(?:(?:no|pelo) spotify )?(.+?)(?: (?:(?:no|pelo|do) spotify|(?:pra|para) mim))*")
    private val filler = Regex(
        "^(?:(?:a|as|o|um|uma|umas|alguma) )?(?:(?:banda|cantora?|artista|rapper|dupla) (?:chamad[oa] )?|(?:musicas?|cancao|som) (?:d[aeo]s? (?:(?:banda|cantora?|artista|rapper|dupla) )?|chamada )?)?",
    )

    private val kind = Regex("\\b(?:(musica|cancao|som)|(banda|cantora?|artista|rapper|dupla))\\b")
    private val by = Regex(
        " (?:(?:d[aeo]s?|com|pel[ao]|(?:cantada|tocada|interpretada) pel[ao]) (?:banda|cantora?|grupo|dupla|artista|rapper)" +
            "|(?:cantada|tocada|interpretada) (?:por|pel[ao]s?)) (.+)$",
    )

    private const val DAY = "((?:(?:de|do|da|para|pra|na|no|em|desta|dessa|proxima|proximo) )*(?:hoje|amanha|depois de amanha" +
        "|(?:segunda|terca|quarta|quinta|sexta)(?: feira)?(?: que vem)?|sabado|domingo|dia [a-z0-9 ]+))"
    private val nextAppointment = Regex("(?:qual (?:e )?)?(?:o )?(?:meu )?proximo compromisso(?: .*)?")
    private const val ASK = "(?:(?:voce )?(?:pode |poderia |consegue |quero que voce |quero |gostaria de )?(?:me )?" +
        "(?:le|leia|ler|list[ae]r?|mostr[ae]r?|fal[ae]r?|diz|diga|dizer|da|de|dar|faz|faca|fazer|pass[ae]r?|cont[ae]r?" +
        "|ger[ae]r?|abr[ae]|abrir|ver|ouvir|quero|como (?:esta|ta)|(?:qual|quais)(?: e| sao)?) )?"
    private const val AGENDA = "(?:a )?(?:minha )?agenda"
    private const val ITEMS = "(?:todos )?(?:os |o )?(?:meus |meu )?compromissos?(?: marcados?)?(?: que (?:eu )?tenho| (?:eu )?tenho)?"
    private val readDay = Regex(
        "(?:$ASK(?:o )?que (?:eu )?(?:tenho|tem)(?: (?:marcado|na agenda|na minha agenda|pra fazer|para fazer))*" +
            "|$ASK(?:$AGENDA|$ITEMS)" +
            // "Resumo" sozinho pode ser de outro assunto, então precisa dizer do quê ou de que dia.
            "|$ASK(?:um |o )?(?:breve )?(?:relatorio|resumo)" +
            "(?: (?:de|da|do|dos|com|sobre) (?:$AGENDA|$ITEMS)| diario|(?= .))" +
            "|(?:tenho|tem) (?:algo|alguma coisa|algum compromisso|compromissos?)(?: marcado)?" +
            ")(?: (?:do|no|deste|desse) (?:meu )?dia)?(?: $DAY)?(?: na (?:minha )?agenda)?",
    )
    private val wholeDay = Regex("\\b(?:relatorio|resumo|todos)\\b")

    /** Só o que parece pergunta ou pedido de pesquisa vai para a internet; o resto fica no celular. */
    private val question = Regex(
        "(?:(?:voce )?(?:pode |poderia |consegue |quero que (?:voce )?)?(?:me )?" +
            "(?:pesquis|procur|busc|expli[cq]|resum|dissert|compar|descrev|ensin)\\w* .+" +
            "|(?:voce )?(?:pode |poderia )?(?:me )?(?:fala|fale|falar|conta|conte|contar|diz|diga|dizer) .+" +
            "|(?:e )?(?:o que|oque|quem|qual|quais|quantos?|quantas?|quando|onde|como|por ?que|por qual|(?:para|pra|em) que" +
            "|de onde|e verdade que|sera que|voce sabe|quero saber|existem?) .+" +
            "|que (?:horas|dia|ano|pais|cidade|idioma|tipo|time|filme|livro|animal|temperatura) .+" +
            "|(?:previsao do tempo|noticias?|resultado|cotacao|significado|receita)(?: .+)?)",
    )
    private val personal = Regex(
        "\\b(?:agenda|calendario|compromissos?|lembretes?|desmar\\w+|remar\\w+" +
            "|(?:meu|minha|meus|minhas) (?:consultas?|reuni\\w+|dentista|medic[oa]|exames?|voos?|senhas?|contas?))\\b",
    )
    private val enough = Regex(
        "(?:(?:agora|ok|ah|certo|beleza|legal|otimo|show|perfeito|muito|muitissimo|ja|entao|e|era|bom|bem|jarvis) )*" +
            "(?:nao|chega|pare|parar|para|cancela|deixa|esquece|obrigad[oa]|valeu|ta bom|esta bom|so isso|tchau|entendi|entendido|compreendi|isso e tudo|por (?:hoje|enquanto) e so" +
            "|ate (?:logo|mais)|(?:pode )?(?:encerr|finaliz)(?:a|e|ar)(?: (?:a )?(?:conversa|pesquisa))?|pode parar|fim)" +
            "(?: (?:nao|quero|precisa|obrigad[oa]|valeu|pra la|para la|jarvis|por favor|agora|isso|ja|e|muito|pela|ajuda|tudo|so|tchau))*",
    )

    /** Pedidos curtos que quase nunca continuam: dá para atender sem esperar o silêncio. */
    private val whole = Regex(
        "(?:que horas sao(?: agora)?|que dia (?:e )?hoje|qual (?:e )?(?:o )?seu nome" +
            "|(?:pausa|pausar|pause)$MUSIC|(?:para|parar|pare) (?:a )?musica|(?:proxima|pula|pular|pule|avanca|passa) (?:(?:a|essa|esta) )?(?:musica|faixa)" +
            "|(?:volta|voltar) (?:a )?musica|(?:musica|faixa) anterior|(?:continua|continuar|despausa)(?: a)? musica" +
            "|que musica (?:e|esta tocando|ta tocando)(?: essa| esta)|que musica (?:esta|ta) tocando|quem (?:esta|ta) cantando" +
            "|(?:o )?que (?:eu )?tenho (?:hoje|amanha)|(?:quais (?:sao )?)?(?:os )?meus compromissos de (?:hoje|amanha)" +
            "|qual (?:e )?(?:o )?(?:meu )?proximo compromisso)",
    )

    fun complete(spoken: String): Boolean {
        val said = AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim()
        return whole.matches(said.replace(prefix, "").replace(suffix, ""))
    }

    fun isPersonal(body: String) = personal.containsMatchIn(body)

    private val thanks = Regex("\\b(?:obrigad[oa]|valeu)\\b")

    fun thanks(spoken: String) = endsConversation(spoken) && thanks.containsMatchIn(AppointmentParser.fold(spoken))

    private val answer = Regex("(?:sim|nao|pode|pode sim|sim pode|pode apagar)")

    /** A resposta curta a uma pergunta de sim ou não, que não precisa esperar o silêncio. */
    fun answers(spoken: String) = answer.matches(AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim())

    /** Encerra a conversa sobre uma pesquisa, sem confundir com "não entendi, explique melhor". */
    fun endsConversation(spoken: String) =
        enough.matches(AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim())

    /** Sem [notes], "a lista de presidentes do Brasil" pode ser uma pesquisa. */
    fun parse(spoken: String, now: LocalDateTime = LocalDateTime.now(), notes: Boolean = true, titles: List<String> = emptyList()): Command {
        // `folded` tem os mesmos índices de `text`, então a busca mantém os acentos originais.
        val text = spoken.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .trim().replace(Regex(" +"), " ")
        val folded = AppointmentParser.fold(text)
        val start = prefix.find(folded)?.range?.last?.plus(1) ?: 0
        val end = suffix.find(folded)?.range?.first?.coerceAtLeast(start) ?: folded.length
        val body = folded.substring(start, end)

        exact.firstOrNull { (regex, _) -> regex.matches(body) }?.let { return it.second }
        spotify.matchEntire(body)?.groups?.get(1)?.let { return song(text.substring(start + it.range.first, start + it.range.last + 1)) }
        if (Ask.needsTopic(body)) return Command.Topic
        // "Quero ouvir sobre Roma" não é música, nem "abra uma pesquisa sobre Roma" é um app.
        val seeks = Ask.seeks(body)
        if (seeks && !Ask.isLocal(body)) return Command.Search(spoken.trim())
        if (notes) NoteParser.parse(spoken, now, titles)?.let { return Command.Note(it) }
        VolumeParser.parse(spoken)?.let { return Command.Volume(it) }
        ClockParser.parse(spoken, now)?.let { return Command.Clock(it) }
        if (nextAppointment.matches(body)) return Command.NextAppointment
        readDay.matchEntire(body)?.let { match ->
            val whole = wholeDay.containsMatchIn(body)
            val day = match.groupValues[1]
            if (day.isEmpty()) return Command.ReadDay(now.toLocalDate(), whole)
            AppointmentParser.day(day, now)?.let { return Command.ReadDay(it, whole) }
        }
        ChangeParser.parse(spoken, now)?.let { return Command.Reschedule(it) }
        AppointmentParser.parse(spoken, now)?.let { return Command.Schedule(it) }
        play.matchEntire(body)?.groups?.get(1)?.let { return song(text.substring(start + it.range.first, start + it.range.last + 1)) }
        open.matchEntire(body)?.groups?.get(1)?.let { group ->
            return Command.OpenApp(text.substring(start + group.range.first, start + group.range.last + 1))
        }
        if ((seeks || question.matches(body)) && !isPersonal(body) && !Ask.isPrivate(body)) return Command.Search(spoken.trim())
        return Command.Unknown(spoken.trim())
    }

    /** Separa a música de quem canta, para o Spotify não procurar as palavras "da banda". */
    private fun song(said: String): Command.Play {
        val folded = AppointmentParser.fold(said)
        val skip = (filler.find(folded)?.value?.length ?: 0).let { if (it < said.length) it else 0 }
        val named = kind.findAll(folded.substring(0, skip)).lastOrNull()
        val singer = by.find(folded, skip)?.takeIf { it.range.first > skip }
        if (singer != null) {
            val song = said.substring(skip, singer.range.first)
            val artist = said.substring(singer.groups[1]!!.range.first)
            return Command.Play("$song $artist", song, artist)
        }
        val name = said.substring(skip)
        return when {
            named == null -> Command.Play(name)
            named.groupValues[2].isNotEmpty() -> Command.Play(name, artist = name)
            // "Músicas do Legião Urbana" e "um som do Djavan" pedem um artista, não uma faixa.
            Regex("(?:musicas|(?:musica|cancao|som) d[aeo]s?) $").containsMatchIn(folded.substring(0, skip)) -> Command.Play(name)
            else -> Command.Play(name, song = name)
        }
    }
}
