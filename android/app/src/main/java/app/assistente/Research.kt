package app.assistente

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Pesquisa e explica usando o Gemini com a Pesquisa Google. Envia só a conversa sobre o assunto. */
class Research(private val key: String) {
    data class Source(val title: String, val url: String)

    /**
     * [suggestions] é o HTML das sugestões do Google, que os termos do serviço mandam exibir junto.
     * [fromAi] é falso para o que o app montou no próprio celular, como a lista da agenda.
     */
    data class Answer(
        val text: String, val sources: List<Source> = emptyList(), val suggestions: String? = null,
        val fromAi: Boolean = true,
    )

    data class Message(val fromUser: Boolean, val text: String)

    /** [message] é a frase que o assistente fala. */
    class Failure(override val message: String) : Exception(message)

    fun ask(conversation: List<Message>, today: LocalDate): Answer =
        parse(call("$BASE:generateContent", request(conversation, today)))

    /** Confere a chave sem gastar pesquisas. */
    fun check() {
        call(BASE, null)
    }

    private fun call(address: String, body: String?): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 40_000
            connection.setRequestProperty("x-goog-api-key", key)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = connection.responseCode
            if (code == 200) return connection.inputStream.use { it.readBytes().decodeToString() }
            val error = connection.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
            throw Failure(explain(code, error))
        } catch (e: IOException) {
            throw Failure("Não consegui pesquisar. Veja se o celular está com internet.")
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val MODEL = "gemini-2.5-flash-lite"
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models/$MODEL"
        private const val MAX_MESSAGES = 10

        private fun instructions(today: LocalDate) = """
            Você é um assistente de voz brasileiro. Hoje é ${today.dayOfMonth} de ${Say.month(today)} de ${today.year}.
            Use a Pesquisa Google para se basear em fontes e junte o que elas dizem com as suas palavras.
            Sua resposta será lida em voz alta: escreva em português do Brasil, em frases simples e corridas,
            sem listas, títulos, símbolos de formatação, links ou números de citação.
            Na primeira resposta sobre um assunto, seja breve: duas ou três frases, até 50 palavras.
            Termine com uma única pergunta curta que ofereça aprofundar um ponto interessante e específico do
            assunto, sem usar fórmulas genéricas como "quer saber mais?".
            Se a pessoa aceitar ou pedir mais, desenvolva o ponto em um texto de 120 a 180 palavras, bem encadeado,
            e termine com outra pergunta desse tipo.
            Se as fontes discordarem ou faltarem, diga isso. Não invente dados.
            Em saúde, direito e finanças, lembre em poucas palavras de confirmar com um profissional.
        """.trimIndent()

        fun request(conversation: List<Message>, today: LocalDate): String {
            // A conversa enviada precisa começar por uma fala da pessoa.
            val recent = conversation.takeLast(MAX_MESSAGES).dropWhile { !it.fromUser }
            fun parts(text: String) = JSONArray().put(JSONObject().put("text", text))
            return JSONObject()
                .put("systemInstruction", JSONObject().put("parts", parts(instructions(today))))
                .put(
                    "contents",
                    JSONArray().apply {
                        recent.forEach {
                            put(JSONObject().put("role", if (it.fromUser) "user" else "model").put("parts", parts(it.text)))
                        }
                    },
                )
                .put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
                .put("generationConfig", JSONObject().put("maxOutputTokens", 1024))
                .toString()
        }

        fun parse(body: String): Answer {
            val candidate = try {
                JSONObject(body).optJSONArray("candidates")?.optJSONObject(0)
            } catch (e: JSONException) {
                null
            }
            val text = candidate?.optJSONObject("content")?.optJSONArray("parts").objects()
                .filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }.trim()
            if (text.isEmpty()) throw Failure("Não encontrei uma resposta para isso.")
            val grounding = candidate?.optJSONObject("groundingMetadata")
            val sources = grounding?.optJSONArray("groundingChunks").objects().mapNotNull { chunk ->
                chunk.optJSONObject("web")?.let { web ->
                    val url = web.optString("uri")
                    if (url.startsWith("https://")) Source(web.optString("title").ifEmpty { "Fonte" }, url) else null
                }
            }.distinctBy { it.title }
            val suggestions = grounding?.optJSONObject("searchEntryPoint")?.optString("renderedContent")
            return Answer(text, sources, suggestions?.takeIf { it.isNotBlank() })
        }

        fun explain(code: Int, body: String): String = when {
            "API_KEY_INVALID" in body || code == 401 || code == 403 ->
                "A chave de pesquisa não foi aceita. Confira em Ajustes."
            code == 429 -> "O limite grátis de pesquisas acabou por enquanto. Tente mais tarde."
            code == 404 -> "O modelo de pesquisa saiu do ar. O app precisa ser atualizado."
            code >= 500 -> "O serviço de pesquisa está instável. Tente de novo daqui a pouco."
            else -> "Não consegui pesquisar. Erro $code."
        }

        /** Tira marcas de formatação que a voz leria como símbolos. */
        fun spoken(text: String) = text.replace(Regex("\\[\\d+(?:, ?\\d+)*]|[*#_`]+"), "").replace(Regex("\\s+"), " ").trim()

        private fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
    }
}
