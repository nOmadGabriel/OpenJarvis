package app.assistente

/**
 * Percebe que a pessoa quer saber de algo, dito do jeito dela. Primeiro vêm os comandos do celular;
 * o que sobra e tem assunto é tratado como pergunta, sem exigir uma palavra de início.
 */
object Ask {
    /** Palavras de apoio que vêm antes do pedido: "será que você pode me". */
    private const val EASY = "(?:(?:eu|voce|vc|tu|tenho|pode|pra|para|poderia|podia|consegue|conseguiria|da|tem|como|por|favor|me|mim|quero|queria|gostaria|preciso|que|de|agora" +
        "|ai|la|faz|faca|fazer|uma?|o|a|e|vai|vamos|bora|entao|olha|ah|bom|bem|ei|oi|sera|so|gente|nos|ver|se|dar|de|jarvis) )*"
    private const val SEEK = "(?:pesquis\\w*|procur\\w*|busc\\w*|busqu\\w*|expli[cq]\\w*|resum(?:a|e|ir|indo)|dissert\\w*|compar(?:a|e|ar)|descrev\\w*|ensin(?:a|e|ar)" +
        "|investig(?:a|ue|ar)|esclare[cç]\\w*|descubr\\w*|descobr\\w*|aprofund\\w*)"
    private const val MATTER = "(?:informac\\w+|infos?|informe|detalhes|dados|curiosidades?|explicac\\w+|resumo|resumao|pesquisa|busca|pesquisada|olhada|materias?|novidades|noticias" +
        "|historia|aula|algo|alguma coisa|tudo|mais|um pouco|coisas|fatos?)"
    private const val ABOUT = "(?:sobre|a respeito|acerca|em relacao|relacionad\\w+|referentes?)"
    private const val WEB = "(?:na internet|na web|no google|na wikipedia)"

    private val seeks = Regex(
        "$EASY$SEEK .+" +
            "|(?:.+ )?$MATTER(?: \\w+){0,3} $ABOUT .+" +
            "|(?:.+ )?(?:informac\\w+|curiosidades|detalhes|explicac\\w+) d[aeo]s? .+" +
            "|$EASY(?:saber|entender|aprender|conhecer|ouvir|falar|conversar|ler|estudar)(?: \\w+){0,2} $ABOUT .+" +
            "|(?:eu )?(?:quero|queria|gostaria de|preciso) (?:saber|entender|aprender|conhecer|descobrir) .+" +
            "|${EASY}lembr(?:a|e|ar) (?:quem|qual|quais|onde|o que (?:e|foi|era|sao)) .+" +
            "|(?:.+ )?(?:sabe|acha|diz|conta|fala) (?:\\w+ ){0,2}$ABOUT .+",
    )

    /** O pedido sem o assunto: "busque para mim", "me explica uma coisa". */
    private val alone = Regex(
        "$EASY(?:$SEEK|pergunta|perguntar|tirar uma duvida|duvida|pesquisar|$MATTER)" +
            "(?: (?:pra mim|para mim|uma coisa|alguma coisa|algo|isso|uma pesquisa|um negocio|um assunto|sobre|sobre uma coisa|sobre um assunto|ai|por favor|$WEB))*",
    )
    private val aboutOnly = Regex("$EASY(?:algo|alguma coisa|tudo|mais|um pouco|coisas|olhada|aula|historia|dados|fatos?)")

    /** Falam de algo que está no celular, então os outros comandos têm a vez. */
    private val local = Regex(
        "\\b(?:notas?|listas?|anotac\\w+|agenda|compromissos?|alarmes?|despertador|timer|temporizador|volume|spotify|musicas?|cancao|cancoes|playlist|lembretes?)\\b" +
            "|^$EASY(?:anot|marc|marq|agend|cri[ae]|coloc|coloq|adicion|escrev|registr|lembr(?:a|e|ar) (?:de|que)\\b)",
    )

    /** O que pertence à pessoa e não deve ir para a internet. */
    private val private = Regex(
        "\\b(?:senhas?|cpf|rg|(?:meu|minha|meus|minhas) (?:consultas?|reuni\\w+|dentista|medic[oa]|exames?|voos?|contas?|cartao|cartoes|banco|endereco|telefone|numero|emails?|e mails?" +
            "|mensage\\w+|fotos?|contatos?|pacientes?|notas?|listas?|agenda|compromissos?|lembretes?|saldo|extrato|pix))\\b",
    )

    /** Pedidos de ação que o app não faz. Podem trazer recados e nomes, então ficam no celular. */
    private val action = Regex(
        "$EASY(?:mand(?:a|e|ar)|envi(?:a|e|ar)|respond(?:a|e|er) (?:a|o|para|pra)|encaminh(?:a|e|ar)|(?:lig(?:a|ar|ue)|telefon(?:a|e|ar)) (?:a|o|para|pra|pro)|deslig(?:a|ue|ar)|acend(?:a|e|er)" +
            "|apag(?:a|ue|ar)|delet(?:a|e|ar)|exclu(?:a|i|ir)|remov(?:a|e|er)|pag(?:a|ue|ar)|compr(?:a|e|ar)|tir(?:a|e|ar)|grav(?:a|e|ar)|instal(?:a|e|ar)|desinstal(?:a|e|ar)" +
            "|ativ(?:a|e|ar)|desativ(?:a|e|ar)|conect(?:a|e|ar)|cham(?:a|e|ar) (?:a|o|um|uma)|fech(?:a|e|ar)|confirm(?:a|e|ar)|marc(?:a|ar) (?!d)|marque|desmar\\w+|remar\\w+|cancel(?:a|e|ar)" +
            "|adi(?:a|e|ar)|lembr(?:a|e|ar) (?:de|que)|escrev(?:a|e|er) (?:um |uma |o |a )?(?:mensagem|email|e mail|recado|zap|whatsapp)|reinici(?:a|e|ar)|bloquei(?:a|e|ar)|desbloquei(?:a|e|ar)) .+",
    )
    /** Mudar algo do celular que nenhum comando entendeu. */
    private val change = Regex("$EASY(?:(?:mud|alter|edit|ajust|adiant|atras|reagend)(?:a|e|ar)|troc(?:a|ar)|troque) (?:\\w+ )*?(?:alarmes?|despertador|timer|temporizador|notas?|listas?|agenda|compromissos?|volume)\\b.*")
    private val greeting = Regex("(?:(?:oi|ola|opa|e ai|bom dia|boa tarde|boa noite|tudo (?:bem|bom)|como (?:vai|esta)(?: voce)?|jarvis) ?)+")
    private val small = setOf(
        "o", "a", "os", "as", "um", "uma", "de", "do", "da", "dos", "das", "e", "em", "no", "na", "nos", "nas", "que", "para", "pra", "por", "com", "sobre", "me", "mim", "eu", "voce", "se",
        "ai", "la", "ja", "ah", "eh", "ne", "entao", "ta", "esta", "isso", "isto", "aqui", "agora", "muito", "bem", "mais", "ok", "favor", "sim", "nao", "hum",
    )

    /** Pede uma pesquisa às claras. [body] vem sem acentos nem pontuação. */
    fun seeks(body: String) = seeks.matches(body) && !isPrivate(body)

    fun isPrivate(body: String) = private.containsMatchIn(body)

    fun isLocal(body: String) = local.containsMatchIn(body)

    /** Falta dizer o assunto. */
    fun needsTopic(body: String) = alone.matches(body) && !aboutOnly.matches(body)

    /** Não deve ir para a internet, nem no meio de uma conversa. */
    fun refuses(spoken: String): Boolean {
        val said = AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim()
        return isPrivate(said) || CommandParser.isPersonal(said) || action.matches(said) || change.matches(said)
    }

    /** Para uma frase que não é comando nenhum: pesquisar, perguntar se é para pesquisar ou admitir que não sabe. */
    fun guess(spoken: String): Command {
        val said = AppointmentParser.fold(spoken).replace(Regex("[^a-z0-9]+"), " ").trim()
        val text = spoken.trim()
        return when {
            CommandParser.endsConversation(spoken) -> Command.Cancel
            greeting.matches(said) -> Command.Greeting
            refuses(spoken) -> Command.Unknown(text)
            else -> when (said.split(' ').count { it.isNotEmpty() && it !in small }) {
                0 -> Command.Unknown(text)
                // Uma palavra solta pode ser um engano da escuta.
                1 -> Command.Doubt(text)
                else -> Command.Search(text)
            }
        }
    }
}
