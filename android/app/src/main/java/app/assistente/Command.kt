package app.assistente

sealed interface Command {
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
                "|(?:o )?que (?:esta|ta) tocando.*|quem (?:esta cantando|ta cantando|canta).*)",
        ) to Command.WhatIsPlaying,
        Regex("(?:que horas sao.*|(?:me )?(?:diz|diga|fala|fale) (?:as|a) horas?.*|horas)") to Command.Time,
        Regex("(?:que dia (?:e|da semana).*|qual (?:e )?(?:a )?data.*|que data e.*)") to Command.Date,
        Regex("(?:(?:qual (?:e )?(?:o )?)?seu nome|como voce se chama|quem e voce)") to Command.Name,
    )
    private val play = Regex(
        "(?:toca|tocar|toque|coloca|colocar|coloque|bota|botar|bote|poe|ponha|reproduz|reproduzir|reproduza" +
            "|quero ouvir|quero escutar) (.+?)(?: (?:no|pelo) spotify)?",
    )
    private val filler = Regex(
        "^(?:(?:a|as|o|um|uma|umas|alguma) )?(?:(?:musicas?|cancao|banda|som) (?:(?:d[aeo]s?|chamada) )?)?",
    )

    fun parse(spoken: String): Command {
        // `folded` tem os mesmos índices de `text`, então a busca mantém os acentos originais.
        val text = spoken.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .trim().replace(Regex(" +"), " ")
        val folded = fold(text)
        val start = prefix.find(folded)?.range?.last?.plus(1) ?: 0
        val end = suffix.find(folded)?.range?.first?.coerceAtLeast(start) ?: folded.length
        val body = folded.substring(start, end)

        exact.firstOrNull { (regex, _) -> regex.matches(body) }?.let { return it.second }
        play.matchEntire(body)?.groups?.get(1)?.let { group ->
            val skip = filler.find(group.value)?.value?.length ?: 0
            val from = if (skip < group.value.length) group.range.first + skip else group.range.first
            return Command.Play(text.substring(start + from, start + group.range.last + 1))
        }
        return Command.Unknown(spoken.trim())
    }

    private fun fold(text: String) = buildString(text.length) {
        for (c in text) {
            val base = java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD)[0]
            append(base.lowercaseChar())
        }
    }
}
