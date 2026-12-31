package app.assistente

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        check(Command.Play("Sabotage", artist = "Sabotage"), "tocar cantor Sabotage", "toque o cantor Sabotage", "toque músicas do cantor Sabotage", "toque o rapper Sabotage")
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
        check(Command.Unknown("Confirme o dentista"), "Confirme o dentista")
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
            "Que horas é minha consulta?", "Quando é o meu dentista", "Confirme o dentista", "que legal", "bom dia",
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

    @Test
    fun `so adianta o que ja esta completo`() {
        listOf("Que horas são?", "que horas são agora", "Jarvis, que dia é hoje", "pausa", "pausa a música", "próxima música", "pula essa faixa", "volta a música",
            "que música é essa", "o que eu tenho hoje", "quais são os meus compromissos de amanhã", "qual é o meu próximo compromisso",
        ).forEach { assertTrue(it, CommandParser.complete(it)) }
        listOf("que horas são em Tóquio", "que horas", "para", "pare o alarme", "próxima", "próxima reunião", "toca", "toca música", "continua", "cancela", "cancela o dentista",
            "o que eu tenho", "aumenta o volume", "anote", "crie uma nota", "que dia", "que música", "",
        ).forEach { assertFalse(it, CommandParser.complete(it)) }
        listOf("Pronto.", "só isso").forEach { assertTrue(it, NoteParser.surelyEnds(it)) }
        listOf("pronto socorro", "não", "só", "fim").forEach { assertFalse(it, NoteParser.surelyEnds(it)) }
    }

    /** O caminho completo, como no serviço. */
    private fun understood(said: String) = CommandParser.parse(said).let { if (it is Command.Unknown) Ask.guess(said) else it }

    private fun kinds(expected: String, vararg said: String) =
        said.mapNotNull { phrase -> understood(phrase)::class.simpleName.takeIf { it != expected }?.let { "$phrase: $it em vez de $expected" } }

    @Test
    fun `pesquisa dita de qualquer jeito`() = assertEquals(
        emptyList<String>(),
        kinds(
            "Search", "busque pra mim a história do café", "busca pra mim quem inventou o avião", "me traga informações sobre abelhas", "me traz informações sobre a segunda guerra mundial",
            "me explica o que é sobre buracos negros", "me explica que sobre buracos negros", "me explica como funciona um motor", "quero saber mais sobre vulcões", "queria entender a inflação",
            "gostaria de aprender sobre astronomia", "você sabe algo sobre o Egito antigo", "me dá um resumo sobre a segunda guerra", "faz uma pesquisa sobre energia solar",
            "faça uma busca sobre carros elétricos", "abra uma pesquisa sobre Roma", "quero ouvir sobre a história de Roma", "dá uma olhada sobre o preço do dólar", "me conta uma curiosidade sobre polvos",
            "procura na internet receita de bolo", "tenho uma dúvida sobre vacinas", "me fala da vida de Machado de Assis", "vamos conversar sobre filosofia", "o que você acha sobre inteligência artificial",
            "tô curioso pra entender a lua", "capital da Austrália", "Santos Dumont inventou o avião mesmo", "altura do monte Everest", "vulcões ativos no mundo", "cachorro pode comer chocolate",
            "meu cachorro pode comer chocolate", "liga dos campeões quem ganhou", "qual a marca de carro mais vendida", "me ajuda a entender física quântica", "me traga detalhes da independência do Brasil",
            "será que existe vida em Marte", "novidades sobre a missão para Marte", "me ensina a fazer pão", "fala um pouco sobre música barroca", "me explica o que é uma nota fiscal",
            "quem ganhou o jogo de ontem", "me descreve a Torre Eiffel", "uma explicação sobre buracos negros", "pesquise sobre o próximo eclipse", "me traga informações sobre o feriado de amanhã",
            "me fala sobre a segunda temporada da série", "me explica a reunião da ONU de amanhã", "o que aconteceu dia 7 de setembro", "busque informações sobre alarmes residenciais",
            "me fala sobre a próxima Copa", "procura pra mim um hotel em Salvador", "me traz notícias de hoje", "resumo do livro Dom Casmurro", "me lembra quem descobriu o Brasil",
        ),
    )

    @Test
    fun `pede o assunto quando falta`() = assertEquals(
        emptyList<String>(),
        kinds("Topic", "pesquise", "busque pra mim", "faz uma pesquisa", "me explica uma coisa", "quero fazer uma pesquisa", "pesquisa no google pra mim", "tenho uma dúvida", "procura pra mim uma coisa"),
    )

    @Test
    fun `comandos do celular continuam comandos`() = assertEquals(
        emptyList<String>(),
        kinds("Play", "toca Legião Urbana", "quero ouvir Djavan", "procura Tempo Perdido no Spotify", "busque no spotify a música Evidências") +
            kinds("OpenApp", "abra o WhatsApp", "abre a câmera") +
            kinds("Note", "crie uma lista de compras", "anote buscar as crianças", "anote pesquisar sobre vacinas", "leia minhas notas", "abra a nota viagem", "me fala o que tem na lista de compras",
                "anote informações sobre o curso", "crie uma nota sobre a história de Roma") +
            kinds("Schedule", "marque buscar o João amanhã às 10h", "marque dentista na quinta às 15h", "marque aula sobre vacinas amanhã às 10h") +
            kinds("ReadDay", "o que eu tenho hoje", "me dá um resumo da agenda", "me fala meus compromissos de amanhã", "resumo do dia") +
            kinds("NextAppointment", "qual é o meu próximo compromisso") + kinds("Clock", "me acorde às 7", "alarme para as 7") + kinds("Volume", "aumenta o volume") +
            kinds("Greeting", "bom dia", "oi, tudo bem?") + kinds("Cancel", "obrigado", "não") + kinds("Doubt", "futebol", "que legal") +
            kinds("Unknown", "manda uma mensagem para a Ana dizendo que vou atrasar", "liga para a minha mãe", "desliga a lanterna", "qual é a minha senha do banco", "procure minhas fotos",
                "Confirme o dentista", "quando é a minha consulta", "me explica minha conta do banco", "pode mandar um zap pro João", "", "é"),
    )

    @Test
    fun `procurar no Spotify e tocar`() {
        check(Command.Play("Evidências", song = "Evidências"), "busque no Spotify a música Evidências")
        check(Command.Play("Tempo Perdido"), "procura Tempo Perdido no Spotify")
    }

    @Test
    fun `sabe quando a conversa acabou`() {
        listOf("entendi", "entendi obrigado", "Ok, obrigado", "muito obrigada", "tá bom, valeu", "era só isso", "não, obrigado", "pode encerrar", "já entendi", "obrigado pela ajuda")
            .forEach { assertTrue(it, CommandParser.endsConversation(it)) }
        listOf("não entendi", "sim", "ok", "certo", "entendi mas e em Marte", "isso", "beleza", "não entendi, explique melhor").forEach { assertFalse(it, CommandParser.endsConversation(it)) }
        assertTrue(CommandParser.thanks("entendi obrigado"))
        assertFalse(CommandParser.thanks("entendi"))
    }

    @Test
    fun `mudar coisas do celular nao vai para a internet`() {
        listOf("mude o som do alarme", "mudar o nome da lista mercado", "alterar o volume do vizinho").forEach { assertTrue(it, Ask.refuses(it)) }
        listOf("o que mudou na constituição", "me explique a mudança do clima").forEach { assertFalse(it, Ask.refuses(it)) }
    }
}
