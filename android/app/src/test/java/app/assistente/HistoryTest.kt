package app.assistente

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "historico.tsv") }

    @Test
    fun `guarda em ordem e sobrevive a reabrir`() {
        History(file).add(History.Entry(1, "Que horas são?", "Disse a hora"))
        History(file).add(History.Entry(2, "linha\tcom\nquebra", "ok"))
        assertEquals(
            listOf(History.Entry(1, "Que horas são?", "Disse a hora"), History.Entry(2, "linha com quebra", "ok")),
            History(file).all(),
        )
    }

    @Test
    fun `mantem so os ultimos pedidos`() {
        val history = History(file)
        repeat(History.LIMIT + 5) { history.add(History.Entry(it.toLong(), "p$it", "ok")) }
        assertEquals(History.LIMIT, history.all().size)
        assertEquals(5L, history.all().first().at)
    }

    @Test
    fun `apagar remove tudo e linha estragada e ignorada`() {
        file.writeText("lixo\n3\ta\tb\n")
        assertEquals(1, History(file).all().size)
        History(file).clear()
        assertTrue(History(file).all().isEmpty() && !file.exists())
    }
}
