package app.assistente

import app.assistente.AppointmentDialog.Turn
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppointmentTest {
    /** Domingo, 27 de dezembro de 2026, 10:00. */
    private val now = LocalDateTime.of(2026, 12, 27, 10, 0)

    private fun check(phrase: String, title: String?, date: LocalDate?, time: LocalTime?, minutes: Long = 60) {
        val draft = AppointmentParser.parse(phrase, now)
        assertEquals(phrase, listOf(title, date, time, minutes), draft?.let { listOf(it.title, it.date, it.time, it.minutes) })
    }

    private fun dec(day: Int) = LocalDate.of(2026, 12, day)
    private fun jan(day: Int) = LocalDate.of(2027, 1, day)
    private fun at(hour: Int, minute: Int = 0) = LocalTime.of(hour, minute)

    @Test
    fun `dias`() {
        check("Marque dentista na quinta às 15h", "Dentista", dec(31), at(15))
        check("marca reunião com a Ana amanhã às 9:30", "Reunião com a Ana", dec(28), at(9, 30))
        check("Agende jantar para depois de amanhã às 20h", "Jantar", dec(29), at(20))
        check("agendar médico dia 5 às 10 horas", "Médico", jan(5), at(10))
        check("Marque prova dia 31 de janeiro às 8h", "Prova", jan(31), at(8))
        check("Marque exame no dia 10/02 às 7h", "Exame", LocalDate.of(2027, 2, 10), at(7))
        check("marque cabeleireiro na próxima terça-feira às 14h", "Cabeleireiro", dec(29), at(14))
        check("marque missa domingo que vem às 9h", "Missa", jan(3), at(9))
        check("Marque dentista quinta, dia 31, às 15h", "Dentista", dec(31), at(15))
        check("marque revisão do carro daqui a 3 dias às 8h", "Revisão do carro", dec(30), at(8))
        check("marque festa dia primeiro de janeiro às 13h", "Festa", jan(1), at(13))
    }

    @Test
    fun `horas`() {
        check("Marque dentista amanhã às 3 da tarde", "Dentista", dec(28), at(15))
        check("Marque dentista amanhã às três e meia", "Dentista", dec(28), at(15, 30))
        check("marque academia amanhã às 6 da manhã", "Academia", dec(28), at(6))
        check("marque jantar hoje às 8 da noite", "Jantar", dec(27), at(20))
        check("marque jantar amanhã à noite às 8", "Jantar", dec(28), at(20))
        check("marque almoço com o João amanhã ao meio-dia", "Almoço com o João", dec(28), at(12))
        check("marque dentista amanhã às 15h30", "Dentista", dec(28), at(15, 30))
        check("marque reunião amanhã às quinze para as quatro", "Reunião", dec(28), at(15, 45))
        check("marque consulta amanhã à uma da tarde", "Consulta", dec(28), at(13))
        check("marque voo amanhã às 05:10", "Voo", dec(28), at(5, 10))
        check("marque ensaio amanhã às vinte e uma horas", "Ensaio", dec(28), at(21))
    }

    @Test
    fun `duracao`() {
        check("marque curso amanhã das 14h às 17h", "Curso", dec(28), at(14), 180)
        check("marque curso amanhã das 9 às 11", "Curso", dec(28), at(9), 120)
        check("marque reunião amanhã às 10h por meia hora", "Reunião", dec(28), at(10), 30)
        check("marque reunião amanhã às 10h por uma hora e meia", "Reunião", dec(28), at(10), 90)
        check("marque reunião amanhã às 10h por 45 minutos", "Reunião", dec(28), at(10), 45)
    }

    @Test
    fun `outras formas de pedir`() {
        check("Me lembre de pagar a conta de luz amanhã às 10h", "Pagar a conta de luz", dec(28), at(10))
        check("Coloque na minha agenda dentista amanhã às 10h", "Dentista", dec(28), at(10))
        check("crie um compromisso chamado Vistoria amanhã às 10h", "Vistoria", dec(28), at(10))
        check("marque um compromisso com o Paulo amanhã às 10h", "Compromisso com o Paulo", dec(28), at(10))
        check("Hey Jarvis, marque um compromisso", null, null, null)
        check("marque dentista", "Dentista", null, null)
        check("marque dentista 31 de fevereiro às 10h", "Dentista", null, at(10))
    }

    @Test
    fun `o que nao e para marcar`() {
        listOf(
            "Desmarque o dentista", "Remarque dentista para sexta", "coloca a música Tempo Perdido",
            "toca Agenda de Marina", "que horas são", "volta às aulas",
        ).forEach { assertNull(it, AppointmentParser.parse(it, now)) }
        assertEquals(Command.Play("Tempo Perdido", song = "Tempo Perdido"), CommandParser.parse("Coloca a música Tempo Perdido", now))
        assertTrue(CommandParser.parse("Desmarque o dentista", now) is Command.Reschedule)
    }

    @Test
    fun `perguntas sobre a agenda`() {
        fun day(phrase: String, date: LocalDate) =
            assertEquals(phrase, Command.ReadDay(date), CommandParser.parse(phrase, now))
        day("O que eu tenho hoje?", dec(27))
        day("o que tenho amanhã", dec(28))
        day("Quais são meus compromissos de sexta-feira?", jan(1))
        day("minha agenda", dec(27))
        day("Como está minha agenda amanhã?", dec(28))
        day("agenda de amanhã", dec(28))
        day("o que tem na agenda dia 5", jan(5))
        day("tenho algum compromisso na quinta", dec(31))
        day("Quais são meus compromissos do dia", dec(27))
        day("Liste meus compromissos de hoje", dec(27))
        day("Quais compromissos eu tenho hoje", dec(27))
        day("Me fale os compromissos do dia 30", dec(30))
        day("Pode me dizer o que eu tenho amanhã?", dec(28))
        assertEquals(Command.NextAppointment, CommandParser.parse("Qual é o meu próximo compromisso?", now))
        assertTrue(CommandParser.parse("agenda dentista amanhã às 10h", now) is Command.Schedule)
    }

    @Test
    fun `relatorio pede o dia inteiro`() {
        fun report(phrase: String, date: LocalDate) =
            assertEquals(phrase, Command.ReadDay(date, whole = true), CommandParser.parse(phrase, now))
        report("Me dê um relatório dos compromissos do dia", dec(27))
        report("Me faça um relatório dos meus compromissos de hoje, por favor", dec(27))
        report("Relatório do dia", dec(27))
        report("Quero o resumo da minha agenda de amanhã", dec(28))
        report("resumo do dia de amanhã", dec(28))
        report("relatório de sexta", jan(1))
        report("Quais são todos os compromissos de hoje?", dec(27))
    }

    @Test
    fun `resumo de outro assunto e pedidos de mudanca nao leem a agenda`() {
        listOf("resumo", "Me dê um resumo", "Me faça um resumo da Revolução Francesa", "resumo do dia da independência",
            "Apague todos os compromissos de hoje", "Marque um compromisso amanhã às 10h",
        ).forEach { assertTrue(it, CommandParser.parse(it, now) !is Command.ReadDay) }
    }

    private fun dialog(phrase: String, busy: String? = null) =
        AppointmentDialog(AppointmentParser.parse(phrase, now)!!) { _, _ -> busy }

    @Test
    fun `so marca depois do sim`() {
        val talk = dialog("Marque dentista na quinta às 15h")
        assertEquals(Turn.Ask("Dentista, quinta, dia 31, às 15h. Posso marcar?"), talk.open(now))
        assertEquals(
            Turn.Save("Pronto, marquei.", "Dentista", dec(31).atTime(15, 0), dec(31).atTime(16, 0)), talk.answer("Pode", now),
        )
    }

    @Test
    fun `nao, silencio e resposta confusa nunca marcam`() {
        listOf("não", "Não pode", "cancela", "deixa pra lá", "melhor não, ok").forEach {
            val talk = dialog("Marque dentista na quinta às 15h").apply { open(now) }
            assertTrue(it, talk.answer(it, now) is Turn.Stop)
        }
        val talk = dialog("Marque dentista na quinta às 15h").apply { open(now) }
        assertTrue(talk.answer("batata", now) is Turn.Ask)
        assertTrue(talk.answer(null, now) is Turn.Stop)
    }

    @Test
    fun `corrige na confirmacao e pergunta de novo`() {
        val talk = dialog("Marque dentista na quinta às 15h").apply { open(now) }
        assertEquals("Dentista, quinta, dia 31, às 16h. Posso marcar?", talk.answer("Não, às 16h", now).text)
        assertEquals("Dentista, sexta, dia 1 de janeiro, às 16h. Posso marcar?", talk.answer("na sexta", now).text)
        assertTrue(talk.answer("sim, pode marcar às 16h para mim", now) is Turn.Save)
    }

    @Test
    fun `pergunta o que falta`() {
        val talk = dialog("marque um compromisso")
        assertEquals("Qual é o compromisso?", talk.open(now).text)
        assertEquals("Para que dia e hora?", talk.answer("dentista", now).text)
        assertEquals("A que horas?", talk.answer("amanhã", now).text)
        assertEquals("Dentista, amanhã, segunda, dia 28, às 15h. Posso marcar?", talk.answer("três", now).text)
        val quit = dialog("marque um compromisso").apply { open(now) }
        assertTrue(quit.answer("não, deixa", now) is Turn.Stop)
    }

    @Test
    fun `hora que ja passou, conflito e fim diferente`() {
        assertEquals("Esse horário já passou. Para que dia e hora?", dialog("marque café hoje às 8h").open(now).text)
        assertEquals("Café, amanhã, segunda, dia 28, às 8h. Posso marcar?", dialog("marque café às 8h").open(now).text)
        assertEquals("Café, domingo, dia 3 de janeiro, às 8h. Posso marcar?", dialog("marque café domingo às 8h").open(now).text)
        assertEquals("Café, hoje, domingo, dia 27, às 11h. Posso marcar?", dialog("marque café domingo às 11h").open(now).text)
        assertEquals(
            "Curso, amanhã, segunda, dia 28, às 14h, até 17h. Nesse horário você já tem Mercado. Marco mesmo assim?",
            dialog("marque curso amanhã das 14h às 17h", "Mercado").open(now).text,
        )
    }

    @Test
    fun `resumo do dia`() {
        fun event(title: String, hour: Int, allDay: Boolean = false) =
            Agenda.Event(1, title, dec(27).atTime(hour, 0), dec(27).atTime(hour + 1, 0), allDay)
        val events = listOf(event("Feriado", 0, true), event("Café", 8), event("Dentista", 15))
        assertEquals("Você ainda tem 2 compromissos hoje.\nO dia todo, Feriado.\nÀs 15h, Dentista.", Agenda.describe(events, dec(27), now))
        assertEquals(
            "Você tem 3 compromissos hoje, e 1 já passou.\nO dia todo, Feriado.\nÀs 8h, Café.\nÀs 15h, Dentista.",
            Agenda.describe(events, dec(27), now, whole = true),
        )
        assertEquals("Você não tem mais compromissos hoje.", Agenda.describe(listOf(event("Café", 8)), dec(27), now))
        assertEquals(
            "Você tem 1 compromisso hoje, que já passou.\nÀs 8h, Café.",
            Agenda.describe(listOf(event("Café", 8)), dec(27), now, whole = true),
        )
        assertEquals("Você não tem compromissos amanhã, segunda, dia 28.", Agenda.describe(emptyList(), dec(28), now))
        assertEquals("Você não tem compromissos no sábado, dia 2 de janeiro.", Agenda.describe(emptyList(), jan(2), now))
        val full = Agenda.describe((11..22).map { event("Item $it", it) }, dec(27), now)
        assertTrue(full, full.startsWith("Você tem 12 compromissos hoje.\n") && (11..22).all { "Item $it." in full })
    }
}
