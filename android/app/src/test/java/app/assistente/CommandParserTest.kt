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
        check(Command.Play("Legião Urbana"), "Toque Legião Urbana", "toca Legião Urbana no Spotify", "abre o Spotify e toca Legião Urbana")
        check(Command.Play("Legião Urbana", artist = "Legião Urbana"), "Hey Jarvis, toca a banda Legião Urbana")
        check(
            Command.Play("Que País é esse legião urbana", "Que País é esse", "legião urbana"),
            "toque a música Que País é esse, da banda legião urbana no Spotify",
            "toque no Spotify a música Que País é esse da banda legião urbana",
            "toca Que País é esse da banda legião urbana para mim",
        )
        check(Command.Play("Garota de Ipanema"), "toca Garota de Ipanema")
        check(Command.Play("Garota de Ipanema", song = "Garota de Ipanema"), "toca a música Garota de Ipanema")
        check(Command.Play("A Banda", song = "A Banda"), "toca a música A Banda")
        check(Command.Play("Evidências Chitãozinho", "Evidências", "Chitãozinho"), "toca Evidências cantada por Chitãozinho")
        check(Command.Play("Legião Urbana"), "Quero ouvir músicas do Legião Urbana, por favor")
        check(Command.Play("Tempo Perdido", song = "Tempo Perdido"), "Coloca a música Tempo Perdido")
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
        check(Command.Unknown("Desmarque o dentista"), "Desmarque o dentista")
        check(Command.Unknown("volta às aulas"), "volta às aulas")
        check(Command.Unknown(""), "", "  ")
    }

    private fun search(vararg phrases: String) =
        phrases.forEach { assertEquals(it, Command.Search(it), CommandParser.parse(it)) }

    @Test
    fun `perguntas viram pesquisa`() {
        search(
            "Por que o céu é azul?", "Me explique a Revolução Francesa", "Pesquise carros elétricos no Brasil",
            "Quem foi Santos Dumont?", "O que é inflação", "Fale sobre buracos negros", "Qual a altura do Everest?",
            "Que horas são em Tóquio?", "Que dia é o Carnaval?", "Qual a data da independência do Brasil",
            "Quem canta Evidências?", "Compare café e chá", "previsão do tempo para amanhã", "Como fazer pão de queijo?",
        )
    }

    @Test
    fun `assunto pessoal ou solto nao vai para a internet`() {
        listOf(
            "Que horas é minha consulta?", "Quando é o meu dentista", "Desmarque o dentista", "que legal", "bom dia",
            "Fale do meu compromisso de amanhã", "qual é a minha senha do banco",
        ).forEach { assertEquals(it, Command.Unknown(it), CommandParser.parse(it)) }
    }

    @Test
    fun `quando encerrar a conversa da pesquisa`() {
        listOf("não", "Não, obrigado.", "chega", "tá bom", "não precisa", "só isso").forEach {
            assertEquals(it, true, CommandParser.endsConversation(it))
        }
        listOf("sim", "quero", "não entendi, explique melhor", "por que não?", "pode ser").forEach {
            assertEquals(it, false, CommandParser.endsConversation(it))
        }
    }
}
