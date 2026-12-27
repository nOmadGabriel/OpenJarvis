package app.assistente

import org.junit.Assert.assertEquals
import org.junit.Test

class CommandParserTest {
    private fun check(expected: Command, vararg phrases: String) =
        phrases.forEach { assertEquals(it, expected, CommandParser.parse(it)) }

    @Test
    fun `controles de musica`() {
        check(Command.Pause, "pausa", "Pausar a música", "Pare a música, por favor", "pausa o Spotify")
        check(Command.Next, "próxima", "Próxima música", "pula essa música", "Passa a faixa")
        check(Command.Previous, "volta", "música anterior", "Voltar a música")
        check(Command.Resume, "continua", "toca", "Toca a música", "dá play", "Jarvis, continua a música")
        check(Command.WhatIsPlaying, "Que música é essa?", "Qual é o nome dessa música?", "o que está tocando", "Quem está cantando?")
    }

    @Test
    fun `tocar mantem os acentos e tira palavras de apoio`() {
        check(Command.Play("Legião Urbana"), "Toque Legião Urbana", "toca Legião Urbana no Spotify", "Hey Jarvis, toca a banda Legião Urbana")
        check(Command.Play("Legião Urbana"), "Quero ouvir músicas do Legião Urbana, por favor")
        check(Command.Play("Tempo Perdido"), "Coloca a música Tempo Perdido")
        check(Command.Play("minha playlist de treino"), "Toque minha playlist de treino")
        check(Command.Play("rock animado"), "bota um rock animado")
    }

    @Test
    fun `nomes que comecam como palavras de apoio ficam inteiros`() {
        check(Command.Play("Asa Branca"), "toca Asa Branca")
        check(Command.Play("Oasis"), "toca Oasis")
        check(Command.Play("Somente o Sol"), "toca Somente o Sol")
        check(Command.Play("Parabéns pra Você"), "toca Parabéns pra Você")
    }

    @Test
    fun `hora data nome e cancelar`() {
        check(Command.Time, "Que horas são?", "me diz as horas", "que horas são agora")
        check(Command.Date, "Que dia é hoje?", "qual a data de hoje")
        check(Command.Name, "Qual é o seu nome?", "quem é você")
        check(Command.Cancel, "deixa pra lá", "Cancela")
    }

    @Test
    fun `o que nao conhece vira desconhecido`() {
        check(Command.Unknown("Marque dentista na quinta às 15h"), "Marque dentista na quinta às 15h")
        check(Command.Unknown("volta às aulas"), "volta às aulas")
        check(Command.Unknown(""), "", "  ")
    }
}
