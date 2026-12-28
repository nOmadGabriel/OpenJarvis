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
}
