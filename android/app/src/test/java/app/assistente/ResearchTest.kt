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
}
