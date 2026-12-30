package app.assistente

import app.assistente.Research.Message
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchTest {
    private val today = LocalDate.of(2026, 12, 27)

    @Test
    fun `pedido leva so a conversa e liga a pesquisa`() {
        val sent = JSONObject(Research.request(listOf(Message(true, "Por que o céu é azul?")), today, true))
        assertEquals(setOf("systemInstruction", "contents", "tools", "generationConfig"), sent.keys().asSequence().toSet())
        val contents = sent.getJSONArray("contents")
        assertEquals(1, contents.length())
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        assertEquals("Por que o céu é azul?", contents.getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertTrue(sent.getJSONArray("tools").getJSONObject(0).has("googleSearch"))
        assertTrue("27 de dezembro de 2026" in sent.toString())
        val plain = JSONObject(Research.request(listOf(Message(true, "Oi")), today, false))
        assertTrue(!plain.has("tools") && "sem acesso à internet" in plain.toString())
    }

    @Test
    fun `conversa longa e cortada e comeca pela pessoa`() {
        val long = (0 until 15).map { Message(it % 2 == 0, "m$it") }
        val contents = JSONObject(Research.request(long, today, true)).getJSONArray("contents")
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        assertTrue("m14" in contents.toString() && "m4\"" !in contents.toString())
    }

    @Test
    fun `le texto, fontes e sugestoes`() {
        val answer = Research.parse(
            """{"candidates":[{"content":{"parts":[{"text":"rascunho","thought":true},{"text":"Porque "},{"text":"sim."}]},
            "groundingMetadata":{"searchEntryPoint":{"renderedContent":"<div>x</div>"},"groundingChunks":[
            {"web":{"uri":"https://a","title":"nasa.gov"}},{"web":{"uri":"https://b","title":"nasa.gov"}},
            {"web":{"uri":"javascript:x","title":"ruim"}},{"maps":{}}]}}]}""",
        )
        assertEquals(Research.Answer("Porque sim.", listOf(Research.Source("nasa.gov", "https://a")), "<div>x</div>"), answer)
        val plain = Research.parse("""{"candidates":[{"content":{"parts":[{"text":"Oi"}]}}]}""")
        assertTrue(plain.sources.isEmpty())
        assertNull(plain.suggestions)
    }

    @Test
    fun `resposta vazia, bloqueada ou estragada vira aviso`() {
        listOf("""{"promptFeedback":{"blockReason":"SAFETY"}}""", """{"candidates":[{"finishReason":"SAFETY"}]}""", "<html>").forEach {
            assertThrows(it, Research.Failure::class.java) { Research.parse(it) }
        }
    }

    @Test
    fun `erros e texto falado`() {
        assertTrue("chave" in Research.explain(400, """{"reason": "API_KEY_INVALID"}"""))
        assertTrue("limite" in Research.explain(429, ""))
        assertEquals("O céu é azul. Quer ver?", Research.spoken("**O céu** é azul.[1, 2]\n\nQuer ver?"))
    }

    @Test
    fun `sem direito a pesquisa responde com o que a IA sabe`() {
        val tried = mutableListOf<Research.Way>()
        val way = Research.firstWorking(Research.WAYS, { emptyList() }) {
            tried += it
            if (it.model.startsWith("gemini-2.5")) throw Research.Failure("", 404, final = false)
            if (it.search) throw Research.Failure("", 429, final = false)
            it
        }
        assertEquals(Research.Way("gemini-3.5-flash-lite", false), way)
        assertEquals(3, tried.size)
    }

    @Test
    fun `falhas na troca de modelo`() {
        var listed = 0
        fun run(code: Int, final: Boolean = false) = assertThrows(Research.Failure::class.java) {
            Research.firstWorking(Research.WAYS, { listOf<String>().also { listed++ } }) { throw Research.Failure("", code, final) }
        }.code
        assertEquals(429, run(429))
        assertEquals(400, run(400, final = true))
        assertEquals(0, listed)
        assertEquals(404, run(404))
        assertEquals(1, listed)
        val new = Research.firstWorking(Research.WAYS, { listOf("gemini-9-flash") }) {
            if (it.model != "gemini-9-flash") throw Research.Failure("", 404, final = false)
            it
        }
        assertEquals(false, new.search)
    }

    @Test
    fun `escolhe modelos rapidos e estaveis da lista do Google`() {
        fun model(name: String, method: String = "generateContent") =
            """{"name":"models/$name","supportedGenerationMethods":["$method"]}"""
        val list = listOf(
            model("gemini-4-pro"), model("gemini-3.8-flash"), model("gemini-5-flash"), model("gemini-5-flash-lite"),
            model("gemini-6-flash-preview"), model("gemini-7-flash", "embedContent"),
        )
        assertEquals(
            listOf("gemini-5-flash-lite", "gemini-5-flash", "gemini-3.8-flash"),
            Research.available("""{"models":[${list.joinToString(",")}]}"""),
        )
    }

    private val sky = Wikipedia.Article("Céu", "https://pt.wikipedia.org/wiki/C%C3%A9u", "O céu é...")
    private val light = Wikipedia.Article("Luz", "https://pt.wikipedia.org/wiki/Luz", "A luz é...")

    @Test
    fun `le artigos da Wikipedia na ordem da busca`() {
        val body = """{"query":{"pages":[
            {"index":2,"title":"Luz","fullurl":"https://pt.wikipedia.org/wiki/Luz","extract":"A luz é..."},
            {"index":3,"title":"Vazio","fullurl":"https://pt.wikipedia.org/wiki/Vazio","extract":""},
            {"index":1,"title":"Céu","fullurl":"https://pt.wikipedia.org/wiki/C%C3%A9u","extract":"O céu é..."}]}}"""
        assertEquals(listOf(sky, light), Wikipedia.parse(body))
        assertEquals(emptyList<Wikipedia.Article>(), Wikipedia.parse("""{"batchcomplete":true}"""))
    }

    @Test
    fun `tema da busca`() {
        fun said(text: String) = JSONObject().put(
            "candidates",
            org.json.JSONArray().put(JSONObject("""{"content":{"parts":[{}]}}""").apply {
                getJSONObject("content").getJSONArray("parts").getJSONObject(0).put("text", text)
            }),
        ).toString()
        assertEquals("Dispersão de Rayleigh", Research.topic(said("\"Dispersão de Rayleigh.\"\n")))
        assertNull(Research.topic(said("NADA")))
        assertNull(Research.topic("""{"candidates":[]}"""))
    }

    @Test
    fun `cita so os artigos usados`() {
        val both = listOf(sky, light)
        val cited = Research.cite(Research.Answer("O céu é azul. Quer ver?\n\nFONTES: 2"), both)
        assertEquals("O céu é azul. Quer ver?", cited.text)
        assertEquals(listOf(Research.Source("Wikipédia: Luz", light.url)), cited.sources)
        assertEquals(2, Research.cite(Research.Answer("Oi.\n**FONTES:** 1, 2, 9"), both).sources.size)
        val none = Research.cite(Research.Answer("Oi.\nFONTES: nenhuma"), both)
        assertEquals(Research.Answer("Oi."), none)
        assertEquals("Oi.", Research.cite(Research.Answer("Oi."), both).text)
    }

    @Test
    fun `trechos vao junto da ultima fala`() {
        val talk = listOf(Message(true, "a"), Message(false, "b"), Message(true, "c"))
        val sent = JSONObject(Research.request(talk, today, false, listOf(sky))).getJSONArray("contents")
        assertEquals(3, sent.length())
        assertEquals(2, sent.getJSONObject(2).getJSONArray("parts").length())
        assertTrue("artigo Céu" in sent.getJSONObject(2).toString())
    }

    private fun piece(text: String, more: String = "") =
        "data: " + JSONObject().put("candidates", org.json.JSONArray().put(JSONObject("""{"content":{"parts":[{}]}$more}""").apply {
            getJSONObject("content").getJSONArray("parts").getJSONObject(0).put("text", text)
        })) + "\r\n\r\n"

    /** Um Google de mentira, que devolve [pieces] aos poucos. */
    private fun <T> google(pieces: List<String>, status: (String) -> Int = { 200 }, cut: Boolean = false, use: (Research, List<String>) -> T): T {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = java.net.ServerSocket(0, 9, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) { val one = runCatching { server.accept() }.getOrNull() ?: break; kotlin.concurrent.thread(isDaemon = true) { one.use { runCatching { answer(it, pieces, status, cut, asked) } } } }
        }
        return server.use { use(Research("chave", base = "http://127.0.0.1:${it.localPort}/models"), asked) }
    }

    private fun answer(socket: java.net.Socket, pieces: List<String>, status: (String) -> Int, cut: Boolean, asked: MutableList<String>) {
        val input = socket.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
        val path = head.split(' ')[1]
        asked += path
        repeat(Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0) { input.read() }
        val code = status(path)
        val out = socket.getOutputStream()
        fun send(text: String) { out.write(text.toByteArray()); out.flush() }
        send("HTTP/1.1 $code X\r\nConnection: close\r\n${if (cut) "Content-Length: 100000\r\n" else ""}\r\n")
        if (code != 200) return send("{}")
        if ("streamGenerateContent" in path) (if (cut) pieces else pieces + piece("", ",\"finishReason\":\"STOP\"")).forEach { send(it); Thread.sleep(150) } else send(piece("NADA").substring(5))
    }

    private val question = listOf(Message(true, "Por que o céu é azul?"))
    private val searchRefused = { path: String -> if ("2.5" in path) 404 else if ("stream" in path && refusals.incrementAndGet() == 1) 429 else 200 }
    private val refusals = java.util.concurrent.atomic.AtomicInteger()

    @Test
    fun `entrega cada frase assim que ela chega`() {
        val pieces = listOf("O céu é az", "ul. A luz se espa", "lha. Quer saber ma", "is?\n\nFON", "TES: nenhuma\n").map { piece(it) }
        google(pieces, searchRefused) { research, asked ->
            val heard = mutableListOf<Pair<Long, String>>()
            val began = System.nanoTime()
            val answer = research.ask(question, today) { heard += (System.nanoTime() - began) / 1_000_000 to it }
            val whole = (System.nanoTime() - began) / 1_000_000
            assertEquals(listOf("O céu é azul.", "O céu é azul. A luz se espalha.", "O céu é azul. A luz se espalha. Quer saber mais?"), heard.map { it.second })
            assertTrue("a primeira frase não espera o fim", heard[0].first < whole - 300)
            assertEquals("O céu é azul. A luz se espalha. Quer saber mais?", answer.text)
            assertEquals(4, asked.size)
        }
    }

    @Test
    fun `fontes do Google vem no fim`() {
        val pieces = listOf(piece("Oi. Tudo "), piece("bem.", ""","groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://a.com","title":"a"}}]}"""), piece("", ""","groundingMetadata":{"searchEntryPoint":{"renderedContent":"<b>"}}"""))
        google(pieces) { research, asked ->
            val answer = research.ask(question, today)
            assertEquals("Oi. Tudo bem.", answer.text)
            assertEquals(listOf(Research.Source("a", "https://a.com")), answer.sources)
            assertEquals("<b>", answer.suggestions)
            assertEquals(1, asked.size)
        }
    }

    @Test
    fun `queda no meio nao repete a resposta`() {
        google(listOf(piece("O céu é azul. A luz")), cut = true) { research, asked ->
            val heard = mutableListOf<String>()
            val failure = assertThrows(Research.Failure::class.java) { research.ask(question, today) { heard += it } }
            assertEquals(listOf("O céu é azul."), heard)
            assertTrue("interrompida" in failure.message)
            assertEquals(1, asked.size)
        }
    }

    @Test
    fun `tira o tema de uma pergunta clara`() {
        fun topic(said: String) = Research.plainTopic(listOf(Message(true, said)))
        mapOf(
            "Me explique sobre solstício" to "solsticio", "o que é o equinócio?" to "equinocio", "Quem foi Santos Dumont" to "santos dumont", "me traga informações sobre a segunda guerra mundial" to "segunda guerra mundial",
            "Pesquise sobre: abelhas" to "abelhas", "pesquise carros elétricos" to "carros eletricos", "queria saber mais sobre vulcões, por favor" to "vulcoes",
        ).forEach { (said, topic) -> assertEquals(said, topic, topic(said)) }
        assertEquals("motores de carro de formula 1", topic("Me explique sobre motores de carro de Fórmula 1"))
        listOf("Por que o céu é azul?", "me explica como funciona um motor", "o que é isso", "quem ganhou o jogo de ontem", "me fala mais sobre ele", "o que é melhor para dor de cabeça forte à noite")
            .forEach { assertNull(it, topic(it)) }
        assertNull(Research.plainTopic(listOf(Message(true, "a"), Message(false, "b"), Message(true, "e sobre marte"))))
    }

    @Test
    fun `aprofundar usa os mesmos artigos`() {
        fun known(said: String) = Research.known(listOf(Message(true, "o céu"), Message(false, "É azul. Quer mais?", listOf(sky)), Message(true, said)))
        listOf("sim", "Quero sim!", "pode ser", "sim, por favor").forEach { assertEquals(it, listOf(sky), known(it)) }
        listOf("e em Marte?", "não").forEach { assertNull(it, known(it)) }
        assertNull(Research.known(listOf(Message(true, "sim"))))
    }

    @Test
    fun `outro modelo responde quando o primeiro demora`() {
        val slow = { path: String -> if ("2.5" in path) 404 else if ("3.5" in path && "stream" in path) { if (refusals.incrementAndGet() == 1) 429 else { Thread.sleep(7_000); 200 } } else 200 }
        google(listOf(piece("Oi. Tudo bem. ")), slow) { research, asked ->
            val heard = java.util.Collections.synchronizedList(mutableListOf<String>())
            val steps = java.util.Collections.synchronizedList(mutableListOf<String>())
            val began = System.nanoTime()
            assertEquals("Oi. Tudo bem.", research.ask(question, today, { steps += it }) { heard += it }.text)
            assertTrue((System.nanoTime() - began) / 1e9 in 1.9..4.5)
            assertTrue(steps.toString(), steps.any { "respondeu antes" in it })
            Thread.sleep(5_500)
            assertEquals("a resposta atrasada não entra", 1, heard.size)
            assertTrue(asked.any { "3.1" in it })
        }
    }

    @Test
    fun `um sim sem artigos nao espera outro tema`() {
        google(listOf(piece("Oi. Tudo bem. ")), { path: String -> if ("2.5" in path) 404 else 200 }) { research, asked ->
            val steps = java.util.Collections.synchronizedList(mutableListOf<String>())
            research.ask(listOf(Message(true, "Por que o céu é azul?"), Message(false, "Por causa da luz. Quer mais?"), Message(true, "sim")), today, { steps += it })
            assertTrue(asked.toString(), asked.none { ":generateContent" in it })
        }
    }
}
