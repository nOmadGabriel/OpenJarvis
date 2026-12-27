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
        val sent = JSONObject(Research.request(listOf(Message(true, "Por que o céu é azul?")), today))
        assertEquals(setOf("systemInstruction", "contents", "tools", "generationConfig"), sent.keys().asSequence().toSet())
        val contents = sent.getJSONArray("contents")
        assertEquals(1, contents.length())
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        assertEquals("Por que o céu é azul?", contents.getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertTrue(sent.getJSONArray("tools").getJSONObject(0).has("googleSearch"))
        assertTrue("27 de dezembro de 2026" in sent.toString())
    }

    @Test
    fun `conversa longa e cortada e comeca pela pessoa`() {
        val long = (0 until 15).map { Message(it % 2 == 0, "m$it") }
        val contents = JSONObject(Research.request(long, today)).getJSONArray("contents")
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
}
