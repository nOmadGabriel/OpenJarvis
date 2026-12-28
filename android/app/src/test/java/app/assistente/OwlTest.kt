package app.assistente

import java.io.File
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwlTest {
    private val waiting = Status(stage = Status.Stage.WAITING)
    private fun reply(scene: Status.Scene, id: Int) = Status(stage = Status.Stage.REPLYING, scene = scene, sceneId = id)

    @Test
    fun `segue o que o assistente esta fazendo`() {
        val stage = SceneStage()
        stage.show(waiting, 0f)
        assertEquals(SceneStage.Act.SLEEP, stage.act)
        assertTrue(stage.show(waiting.copy(stage = Status.Stage.LISTENING), 1f))
        assertEquals(SceneStage.Act.LISTEN, stage.act)
        assertTrue(stage.show(waiting.copy(stage = Status.Stage.SEARCHING), 2f))
        assertEquals(SceneStage.Act.BOOKS, stage.act)
        assertFalse(stage.show(waiting.copy(stage = Status.Stage.SEARCHING), 3f))
        assertEquals(2f, stage.since)
    }

    @Test
    fun `termina de escrever no quadro antes de cochilar`() {
        val stage = SceneStage()
        stage.show(reply(Status.Scene.BOARD, 1), 0f)
        assertFalse(stage.show(waiting, 3f))
        assertEquals(SceneStage.Act.BOARD, stage.act)
        assertTrue(stage.show(waiting, SceneStage.BOARD_SECONDS + 0.1f))
        assertEquals(SceneStage.Act.SLEEP, stage.act)
    }

    @Test
    fun `um novo chamado e desligar interrompem a cena`() {
        val stage = SceneStage()
        stage.show(reply(Status.Scene.CAULDRON, 1), 0f)
        assertTrue(stage.show(waiting.copy(stage = Status.Stage.LISTENING), 0.5f))
        stage.show(reply(Status.Scene.BOARD, 2), 1f)
        assertTrue(stage.show(Status(), 1.5f))
        assertEquals(SceneStage.Act.SLEEP, stage.act)
    }

    @Test
    fun `cada resposta recomeca o caldeirao e so a longa leva tres ingredientes`() {
        val stage = SceneStage()
        stage.show(reply(Status.Scene.CAULDRON, 1), 0f)
        assertEquals(1, stage.throws.size)
        assertFalse(stage.show(reply(Status.Scene.CAULDRON, 1), 1f))
        assertTrue(stage.show(reply(Status.Scene.CAULDRON, 2).copy(answer = Research.Answer("x")), 5f))
        assertEquals(3, stage.throws.size)
        assertTrue(stage.throws.last() + 0.45f <= stage.boom + 0.01f)
    }

    @Test
    fun `quadro mostra dia e hora`() {
        assertEquals(
            listOf("Dentista", "segunda, 28/12, 15h", "aviso 1 hora antes"),
            Say.board("Dentista", LocalDateTime.of(2026, 12, 28, 15, 0)),
        )
    }

    @Test
    fun `todos os desenhos usados existem e podem ser lidos`() {
        val art = Sketch.read(File("src/main/assets/coruja.txt").readLines())
        val code = File("src/main/java/app/assistente").listFiles()!!.filter { it.name.startsWith("Owl") }.joinToString { it.readText() }
        val used = Regex("(?:sketch\\(canvas, |put\\(canvas, |getValue\\()\"([a-z-]+)\"").findAll(code).map { it.groupValues[1] }.toSet()
        assertTrue(used.size > 15)
        assertEquals(emptySet<String>(), used + setOf("cogumelo", "erva", "estrela") - art.keys)
        for (line in art.values.flatten()) {
            val parts = line.split(' ', limit = if (line.startsWith("line")) 4 else 3)
            assertTrue(line, parts[1] in setOf("accent", "color") || Sketch.color(parts[1]) != null)
            assertEquals('M', Sketch.steps(parts.last()).first().command)
        }
        assertEquals(0x80112233.toInt(), Sketch.color("#112233/0.5"))
    }
}
