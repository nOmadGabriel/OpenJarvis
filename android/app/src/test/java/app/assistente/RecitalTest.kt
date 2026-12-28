package app.assistente

import app.assistente.NoteOrder.ReadAt
import app.assistente.NoteOrder.StopReading
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecitalTest {
    /** Uma segunda-feira. */
    private val now = LocalDateTime.of(2026, 12, 28, 10, 0)
    private val every = DayOfWeek.entries.toSet()
    private val work = DayOfWeek.entries.take(5).toSet()

    private fun order(phrase: String) = (CommandParser.parse(phrase, now) as? Command.Note)?.order

    private fun check(phrase: String, list: String?, time: LocalTime?, days: Set<DayOfWeek> = emptySet(), date: LocalDate? = null) {
        val found = order(phrase) as? ReadAt ?: throw AssertionError("$phrase: ${CommandParser.parse(phrase, now)}")
        assertEquals(phrase, listOf(list, time, days, date), listOf(found.note, found.at.time, found.at.days, found.at.date))
    }

    @Test
    fun `marca a leitura`() {
        val eight = LocalTime.of(8, 0)
        check("Leia minhas notas todo dia às 8h", null, eight, every)
        check("leia minhas notas todos os dias às 8 da manhã", null, eight, every)
        check("Todo dia às 8h, leia minhas notas", null, eight, every)
        check("às 8 horas da noite recite o bloco de notas", null, LocalTime.of(20, 0))
        check("leia a lista de compras amanhã às 18h", "Lista de compras", LocalTime.of(18, 0), date = LocalDate.of(2026, 12, 29))
        check("recite a lista de compras às 18h30", "Lista de compras", LocalTime.of(18, 30))
        check("leia a lista do mercado de segunda a sexta às 7h", "Lista do mercado", LocalTime.of(7, 0), work)
        check("leia minhas notas toda terça às 9h", null, LocalTime.of(9, 0), setOf(DayOfWeek.TUESDAY))
        check("quero que você leia minhas anotações todo dia às 21h", null, LocalTime.of(21, 0), every)
        check("marque um horário para ler minhas notas todo dia às 8h", null, eight, every)
        check("programe a leitura da lista de compras para as 18h", "Lista de compras", LocalTime.of(18, 0))
        check("agende a leitura das minhas notas todo dia às 8h", null, eight, every)
        check("recite os itens registrados todo dia ao meio-dia", null, LocalTime.of(12, 0), every)
        check("leia a nota Remédios todo dia às 8h", "Remédios", eight, every)
        check("marque um horário para ler a nota remédios às 21h", "Remédios", LocalTime.of(21, 0))
        check("leia minhas notas toda manhã", null, null, every)
        check("leia minhas notas daqui a 10 minutos", null, LocalTime.of(10, 10), date = now.toLocalDate())
        check("marque um horário para ler minhas notas", null, null)
    }

    @Test
    fun `desmarca e consulta`() {
        listOf("cancele a leitura das notas", "pare de ler minhas notas", "não leia mais minhas notas", "cancele a leitura marcada", "cancele todas as leituras").forEach {
            assertEquals(it, StopReading(), order(it))
        }
        assertEquals(StopReading("Lista de compras"), order("cancele a leitura da lista de compras"))
        assertEquals(StopReading("Remédios"), order("cancele a leitura da nota remédios"))
        assertEquals(StopReading(null, LocalTime.of(8, 0)), order("cancele a leitura das notas das 8h"))
        assertEquals(StopReading("Lista de compras", LocalTime.of(18, 0)), order("pare de ler a lista de compras às 18h"))
        listOf("que horas você vai ler minhas notas", "quais leituras marcadas", "quais são os horários de leitura", "leituras marcadas").forEach {
            assertEquals(it, NoteOrder.WhenRead, order(it))
        }
    }

    @Test
    fun `nao confunde com o resto`() {
        listOf("leia minhas notas", "leia a lista de compras", "abra o bloco de notas e recite os itens").forEach { assertTrue(it, order(it) is NoteOrder.Read) }
        assertEquals(NoteOrder.Write(text = "Ler o livro às 8h"), order("anote ler o livro às 8h"))
        assertTrue(order("anote leite na lista de compras") is NoteOrder.Write)
        listOf("cancele o horário do dentista", "cancele a leitura do livro às 8h", "me acorde às 8h", "cancela o alarme das 7", "marque clube de leitura na quinta às 15h",
            "leia minha agenda", "marque leitura do contrato amanhã às 10h", "o que tenho hoje", "que horas são", "me diga as horas", "mostre as horas", "quando", "quando é o próximo feriado", "que horas é o jogo do Flamengo",
        ).forEach { assertNull(it, order(it)) }
    }

    @Test
    fun `guarda, toca e repete`() {
        val file = File.createTempFile("leituras", ".tsv").apply { delete() }
        val all = Recitals(file)
        val eight = LocalTime.of(8, 0)
        assertEquals(LocalDateTime.of(2026, 12, 29, 8, 0), all.add(null, eight, every, null, now)!!.next)
        assertEquals(LocalDateTime.of(2026, 12, 28, 18, 0), all.add(7, LocalTime.of(18, 0), emptySet(), null, now)!!.next)
        assertNull(all.add(null, eight, emptySet(), now.toLocalDate(), now))
        // A mesma hora troca os dias em vez de ler duas vezes.
        all.add(null, eight, work, null, now)
        all.add(9, eight, every, null, now)
        assertEquals(listOf(7L, null, 9L), Recitals(file).all().map { it.note })
        assertEquals(work, all.of(null).single().days)
        assertEquals(0, all.due(now.plusHours(1)).size)
        assertEquals(listOf(7L), all.due(now.withHour(18)).map { it.note })
        assertEquals("a de uma vez só sai", 2, all.all().size)
        assertEquals(2, all.due(LocalDateTime.of(2026, 12, 29, 8, 0, 1)).size)
        assertEquals(LocalDateTime.of(2026, 12, 30, 8, 0), all.of(null).single().next)
        // Desligado de quarta a sábado: conta uma vez só, e segunda é a próxima.
        assertEquals(1, all.due(LocalDateTime.of(2027, 1, 2, 12, 0)).count { it.note == null })
        assertEquals(LocalDateTime.of(2027, 1, 4, 8, 0), all.of(null).single().next)
        all.remove(all.of(9))
        assertEquals(listOf<Long?>(null), all.all().map { it.note })
        file.delete()
    }
}
