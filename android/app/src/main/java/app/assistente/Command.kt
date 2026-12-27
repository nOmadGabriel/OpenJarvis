package app.assistente

import java.time.LocalDate
import java.time.LocalDateTime

sealed interface Command {
    data class Schedule(val draft: Draft) : Command
    data class ReadDay(val date: LocalDate) : Command
    data object NextAppointment : Command
    data class Search(val question: String) : Command
    data class Play(val query: String) : Command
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
    private val play = Regex(
        "(?:toca|tocar|toque|coloca|colocar|coloque|bota|botar|bote|poe|ponha|reproduz|reproduzir|reproduza" +
            "|quero ouvir|quero escutar) (.+?)(?: (?:no|pelo) spotify)?",
    )
    private val filler = Regex(
        "^(?:(?:a|as|o|um|uma|umas|alguma) )?(?:(?:musicas?|cancao|banda|som) (?:(?:d[aeo]s?|chamada) )?)?",
    )

    private const val DAY = "((?:(?:de|para|pra|na|no|em|desta|dessa|proxima|proximo) )*(?:hoje|amanha|depois de amanha" +
        "|(?:segunda|terca|quarta|quinta|sexta)(?: feira)?(?: que vem)?|sabado|domingo|dia [a-z0-9 ]+))"
    private val nextAppointment = Regex("(?:qual (?:e )?)?(?:o )?(?:meu )?proximo compromisso(?: .*)?")
    private val readDay = Regex(
        "(?:(?:o )?que (?:eu )?(?:tenho|tem)(?: (?:marcado|na agenda|na minha agenda|pra fazer|para fazer))*" +
            "|(?:quais|qual) (?:sao |e )?(?:os |o )?(?:meus |meu )?compromissos?" +
            "|(?:(?:le|leia|ler|mostra|mostre|como esta|como ta|qual e|abre) )?(?:a )?(?:minha )?agenda" +
            "|(?:tenho|tem) (?:algo|alguma coisa|algum compromisso|compromisso)(?: marcado)?" +
            "|meus compromissos)(?: $DAY)?(?: na (?:minha )?agenda)?",
    )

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
        "(?:agora )?(?:nao|chega|pare|parar|para|cancela|deixa|esquece|obrigad[oa]|valeu|ta bom|esta bom|so isso|tchau)" +
            "(?: (?:nao|quero|precisa|obrigad[oa]|valeu|pra la|para la|jarvis|por favor|agora|isso|ja|e))*",
    )

    /** Encerra a conversa sobre uma pesquisa, sem confundir com "não entendi, explique melhor". */
    fun endsConversation(spoken: String) =
        enough.matches(AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim())

    fun parse(spoken: String, now: LocalDateTime = LocalDateTime.now()): Command {
        // `folded` tem os mesmos índices de `text`, então a busca mantém os acentos originais.
        val text = spoken.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .trim().replace(Regex(" +"), " ")
        val folded = AppointmentParser.fold(text)
        val start = prefix.find(folded)?.range?.last?.plus(1) ?: 0
        val end = suffix.find(folded)?.range?.first?.coerceAtLeast(start) ?: folded.length
        val body = folded.substring(start, end)

        exact.firstOrNull { (regex, _) -> regex.matches(body) }?.let { return it.second }
        if (nextAppointment.matches(body)) return Command.NextAppointment
        readDay.matchEntire(body)?.let { match ->
            val day = match.groupValues[1]
            if (day.isEmpty()) return Command.ReadDay(now.toLocalDate())
            AppointmentParser.day(day, now)?.let { return Command.ReadDay(it) }
        }
        AppointmentParser.parse(spoken, now)?.let { return Command.Schedule(it) }
        play.matchEntire(body)?.groups?.get(1)?.let { group ->
            val skip = filler.find(group.value)?.value?.length ?: 0
            val from = if (skip < group.value.length) group.range.first + skip else group.range.first
            return Command.Play(text.substring(start + from, start + group.range.last + 1))
        }
        if (question.matches(body) && !personal.containsMatchIn(body)) return Command.Search(spoken.trim())
        return Command.Unknown(spoken.trim())
    }
}
