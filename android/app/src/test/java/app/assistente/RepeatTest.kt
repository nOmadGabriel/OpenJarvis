package app.assistente

import app.assistente.AppointmentDialog.Turn
import java.time.DayOfWeek
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit.DAYS
import java.time.temporal.ChronoUnit.MONTHS
import java.time.temporal.ChronoUnit.WEEKS
import java.time.temporal.ChronoUnit.YEARS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatTest {
    /** Domingo, 27 de dezembro de 2026, 10:00. */
    private val now = LocalDateTime.of(2026, 12, 27, 10, 0)
    private val zone = ZoneId.of("America/Sao_Paulo")

    private fun dec(day: Int) = LocalDate.of(2026, 12, day)
    private fun jan(day: Int) = LocalDate.of(2027, 1, day)

    private fun check(phrase: String, title: String, repeat: Repeat?, start: LocalDateTime?) {
        val draft = (CommandParser.parse(phrase, now) as? Command.Schedule)?.draft
        assertEquals(phrase, listOf(title, repeat, start), draft?.let { listOf(it.title, it.repeat, it.start(now)) })
    }

    private fun weekly(vararg days: DayOfWeek) = Repeat(WEEKS, days = days.toSet())

    @Test
    fun `toda semana`() {
        check("Marque terapia toda terça às 18h", "Terapia", weekly(TUESDAY), dec(29).atTime(18, 0))
        check("marque academia todas as segundas e quintas às 7h", "Academia", weekly(MONDAY, THURSDAY), dec(28).atTime(7, 0))
        check("marque inglês às terças e quintas às 19h", "Inglês", weekly(TUESDAY, THURSDAY), dec(29).atTime(19, 0))
        check("marque futebol aos sábados às 9h", "Futebol", weekly(SATURDAY), jan(2).atTime(9, 0))
        check("marque reunião de segunda a sexta às 9h", "Reunião", Repeat(WEEKS, days = DayOfWeek.entries.take(5).toSet()), dec(28).atTime(9, 0))
        check("marque caminhada todo domingo às 8h", "Caminhada", weekly(DayOfWeek.SUNDAY), jan(3).atTime(8, 0))
        check("marque terapia toda semana na terça às 18h", "Terapia", Repeat(WEEKS), dec(29).atTime(18, 0))
        check("marque terapia toda terça-feira das 18h às 19h30", "Terapia", weekly(TUESDAY), dec(29).atTime(18, 0))
        check("marque terapia toda terça à noite às 8", "Terapia", weekly(TUESDAY), dec(29).atTime(20, 0))
    }

    @Test
    fun `outros intervalos`() {
        check("me lembre de tomar o remédio todo dia às 8h", "Tomar o remédio", Repeat(DAYS), dec(28).atTime(8, 0))
        check("me lembre de tomar vitamina toda manhã às 11", "Tomar vitamina", Repeat(DAYS), dec(27).atTime(11, 0))
        check("marque faxina a cada 15 dias na sexta às 9h", "Faxina", Repeat(WEEKS, 2), jan(1).atTime(9, 0))
        check("marque faxina toda sexta a cada duas semanas às 9h", "Faxina", Repeat(WEEKS, 2, setOf(FRIDAY)), jan(1).atTime(9, 0))
        check("marque terapia terça sim terça não às 18h", "Terapia", Repeat(WEEKS, 2, setOf(TUESDAY)), dec(29).atTime(18, 0))
        check("marque corrida dia sim dia não às 17h", "Corrida", Repeat(DAYS, 2), dec(27).atTime(17, 0))
        check("me lembre de pagar o aluguel todo dia 10 às 9h", "Pagar o aluguel", Repeat(MONTHS), jan(10).atTime(9, 0))
        check("me lembre de pagar a luz todo mês no dia 5 às 9h", "Pagar a luz", Repeat(MONTHS), jan(5).atTime(9, 0))
        check("marque missa todo primeiro domingo do mês às 9h", "Missa", Repeat(MONTHS, days = setOf(DayOfWeek.SUNDAY), week = 1), jan(3).atTime(9, 0))
        check("marque balanço na última sexta de cada mês às 9h", "Balanço", Repeat(MONTHS, days = setOf(FRIDAY), week = -1), jan(29).atTime(9, 0))
        check("marque aniversário da Ana todo ano no dia 10 de março às 9h", "Aniversário da Ana", Repeat(YEARS), LocalDate.of(2027, 3, 10).atTime(9, 0))
        check("marque aniversário todo dia 10 de março às 9h", "Aniversário", Repeat(YEARS), LocalDate.of(2027, 3, 10).atTime(9, 0))
    }

    @Test
    fun `comeco e fim`() {
        check("marque curso toda terça às 19h até junho", "Curso", weekly(TUESDAY).copy(until = LocalDate.of(2027, 6, 30)), dec(29).atTime(19, 0))
        check("marque curso toda terça até dia 20 de março às 19h", "Curso", weekly(TUESDAY).copy(until = LocalDate.of(2027, 3, 20)), dec(29).atTime(19, 0))
        check("marque curso toda terça às 19h até o fim do ano que vem", "Curso", weekly(TUESDAY).copy(until = LocalDate.of(2027, 12, 31)), dec(29).atTime(19, 0))
        check("marque fisioterapia toda terça às 19h por 10 semanas", "Fisioterapia", weekly(TUESDAY).copy(length = 10 to WEEKS), dec(29).atTime(19, 0))
        check("marque fisioterapia toda terça às 19h por uma hora por 3 meses", "Fisioterapia", weekly(TUESDAY).copy(length = 3 to MONTHS), dec(29).atTime(19, 0))
        check("marque fisioterapia toda terça às 19h dez vezes", "Fisioterapia", weekly(TUESDAY).copy(times = 10), dec(29).atTime(19, 0))
        check("marque curso toda terça às 19h a partir de fevereiro", "Curso", weekly(TUESDAY), LocalDate.of(2027, 2, 2).atTime(19, 0))
        check("marque curso toda terça às 19h a partir do dia 10 de janeiro", "Curso", weekly(TUESDAY), jan(12).atTime(19, 0))
        check("marque curso todo dia às 19h a partir de amanhã", "Curso", Repeat(DAYS), dec(28).atTime(19, 0))
    }

    @Test
    fun `o que nao se repete continua igual`() {
        check("marque almoço com todos amanhã às 12h", "Almoço com todos", null, dec(28).atTime(12, 0))
        check("marque dentista na terça às 15h", "Dentista", null, dec(29).atTime(15, 0))
        check("marque curso amanhã das 14h até as 17h", "Curso", null, dec(28).atTime(14, 0))
        check("marque revisão anual do carro amanhã às 10h", "Revisão anual do carro", null, dec(28).atTime(10, 0))
        check("marque diária da faxineira na terça às 8h", "Diária da faxineira", null, dec(29).atTime(8, 0))
        check("marque reunião mensal com o time", "Reunião com o time", Repeat(MONTHS), null)
    }

    private fun rule(repeat: Repeat, start: LocalDate) = repeat.rule(start, zone)

    @Test
    fun `regra da agenda`() {
        assertEquals("FREQ=WEEKLY;BYDAY=TU", rule(Repeat(WEEKS), dec(29)))
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=TU,TH", rule(Repeat(WEEKS, 2, setOf(THURSDAY, TUESDAY)), dec(29)))
        assertEquals("FREQ=DAILY;COUNT=10", rule(Repeat(DAYS, times = 10), dec(29)))
        assertEquals("FREQ=MONTHLY;BYMONTHDAY=10", rule(Repeat(MONTHS), jan(10)))
        assertEquals("FREQ=MONTHLY;BYDAY=-1FR", rule(Repeat(MONTHS, days = setOf(FRIDAY), week = -1), jan(29)))
        assertEquals("FREQ=YEARLY", rule(Repeat(YEARS), jan(10)))
        // O último dia vale inteiro, no horário de Brasília.
        assertEquals("FREQ=WEEKLY;BYDAY=TU;UNTIL=20270701T025959Z", rule(weekly(TUESDAY).copy(until = LocalDate.of(2027, 6, 30)), dec(29)))
        val begin = jan(5).atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("FREQ=WEEKLY;BYDAY=TU;UNTIL=20270105T205959Z", Repeat.stop("FREQ=WEEKLY;COUNT=9;BYDAY=TU", begin, false))
        assertEquals("FREQ=DAILY;UNTIL=20270104", Repeat.stop("UNTIL=20280101T000000Z;FREQ=DAILY", jan(5).toEpochDay() * 86_400_000, true))
        assertEquals(listOf(dec(29), jan(12), jan(26)), Repeat(WEEKS, 2, times = 3).dates(dec(29)).toList())
        assertEquals(10, Repeat(WEEKS, length = 10 to WEEKS).dates(dec(29)).count())
        assertEquals(listOf(dec(31), jan(31), LocalDate.of(2027, 3, 31)), Repeat(MONTHS).dates(dec(31)).take(3).toList())
    }

    private fun talk(phrase: String, busy: (LocalDateTime) -> String? = { null }) =
        AppointmentDialog(AppointmentParser.parse(phrase, now)!!) { start, _ -> busy(start) }

    @Test
    fun `conversa`() {
        val talk = talk("marque terapia toda terça às 18h")
        assertEquals("Terapia, toda terça, às 18h. Começa na terça, dia 29, sem data para acabar. Posso marcar?", talk.open(now).text)
        assertEquals("Terapia, toda quinta, às 18h. Começa na quinta, dia 31, sem data para acabar. Posso marcar?", talk.answer("não, na quinta", now).text)
        assertEquals("Terapia, toda quinta, às 19h. Começa na quinta, dia 31, sem data para acabar. Posso marcar?", talk.answer("às 19h", now).text)
        assertEquals(Turn.Save("Pronto, marquei.", "Terapia", dec(31).atTime(19, 0), dec(31).atTime(20, 0), weekly(THURSDAY)), talk.answer("sim", now))
        val once = talk("marque terapia toda terça às 18h").apply { open(now) }
        assertEquals("Terapia, terça, dia 29, às 18h. Posso marcar?", once.answer("não, só essa terça", now).text)
        assertNull((once.answer("sim", now) as Turn.Save).repeat)
        assertTrue(talk("marque terapia toda terça às 18h").apply { open(now) }.answer("não", now) is Turn.Stop)
        val asks = talk("marque terapia toda terça")
        assertEquals("A que horas?", asks.open(now).text)
        assertTrue(asks.answer("18h", now).text.startsWith("Terapia, toda terça, às 18h."))
        assertEquals("Para que dia e hora?", talk("marque faxina a cada 15 dias").open(now).text)
        val rent = talk("me lembre de pagar o aluguel todo dia 31 às 9h").open(now).text
        assertEquals("Pagar o aluguel, todo dia 31, às 9h. Começa na quinta, dia 31, sem data para acabar. Os meses sem dia 31 ficam de fora. Posso marcar?", rent)
        assertTrue("e vai até 30 de junho de 2027." in talk("marque curso toda terça às 19h até junho").open(now).text)
        assertTrue(talk("marque curso toda terça às 19h a partir de junho até março").open(now) is Turn.Stop)
        val busy = talk("marque terapia toda terça às 18h") { if (it.toLocalDate() == jan(5)) "Dentista" else null }.open(now).text
        assertTrue(busy, busy.endsWith("Na terça, dia 5 de janeiro, você já tem Dentista nesse horário. Marco mesmo assim?"))
    }
}
