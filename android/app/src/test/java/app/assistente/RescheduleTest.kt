package app.assistente

import app.assistente.ChangeDialog.Turn
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RescheduleTest {
    /** Domingo, 27 de dezembro de 2026, 10:00. */
    private val now = LocalDateTime.of(2026, 12, 27, 10, 0)

    private fun dec(day: Int) = LocalDate.of(2026, 12, day)
    private fun jan(day: Int) = LocalDate.of(2027, 1, day)
    private fun at(hour: Int, minute: Int = 0) = LocalTime.of(hour, minute)

    private fun check(phrase: String, expected: Change?) = assertEquals(phrase, expected, ChangeParser.parse(phrase, now))

    @Test
    fun `pedidos para desmarcar`() {
        check("Desmarque o dentista", Change(false, "Dentista".lowercase()))
        check("cancela o dentista de quinta", Change(false, "dentista", dec(31)))
        check("Cancele a reunião com a Ana amanhã às 15h", Change(false, "reunião com a Ana", dec(28), at(15)))
        check("apaga o compromisso das 15h de amanhã", Change(false, null, dec(28), at(15)))
        check("Pode cancelar meu próximo compromisso?", Change(false, next = true))
        check("tira o dentista da minha agenda", Change(false, "dentista"))
        check("Hey Jarvis, por favor, desmarca a consulta do dia 5", Change(false, "consulta", jan(5)))
        check("Apague todos os compromissos de hoje", Change(false, date = dec(27), all = true))
        check("cancela a terapia de toda terça", Change(false, "terapia", dec(29), forever = true))
        check("Desmarque todas as terapias", Change(false, "terapias", all = true, forever = true))
        check("cancela a terapia para sempre", Change(false, "terapia", forever = true))
        check("cancela a terapia daqui pra frente", Change(false, "terapia", forever = true))
        check("cancela a terapia do dia 5 em diante", Change(false, "terapia", jan(5), forever = true))
        check("desmarcar compromisso", Change(false))
        check("desmarca o que eu tenho amanhã às 10h", Change(false, null, dec(28), at(10)))
    }

    @Test
    fun `pedidos para remarcar`() {
        check("Remarque o dentista para sexta às 16h", Change(true, "dentista", to = NewTime(jan(1), at(16))))
        check("Remarque o dentista de quinta para sexta às 16h", Change(true, "dentista", dec(31), to = NewTime(jan(1), at(16))))
        check("muda a reunião das 15h para as 17h", Change(true, "reunião", null, at(15), NewTime(time = at(17))))
        check("passa o dentista de amanhã pra terça", Change(true, "dentista", dec(28), to = NewTime(dec(29))))
        check("remarca o jantar para dois para sexta às 20h", Change(true, "jantar para dois", to = NewTime(jan(1), at(20))))
        check("adia o dentista em uma hora", Change(true, "dentista", to = NewTime(shift = 60)))
        check("Adie a reunião 30 minutos", Change(true, "reunião", to = NewTime(shift = 30)))
        check("antecipa o dentista em meia hora", Change(true, "dentista", to = NewTime(shift = -30)))
        check("adia o dentista para amanhã às duas da tarde", Change(true, "dentista", to = NewTime(dec(28), at(14))))
        check("passa o dentista para uma hora mais tarde", Change(true, "dentista", to = NewTime(shift = 60)))
        check("remarca o dentista para a semana que vem", Change(true, "dentista", to = NewTime(shift = 7 * 24 * 60)))
        check("mude o compromisso de amanhã às 10h para as 11h", Change(true, null, dec(28), at(10), NewTime(time = at(11))))
        check("remarca o dentista para daqui a 3 dias", Change(true, "dentista", to = NewTime(dec(30))))
        check("remarcar o dentista", Change(true, "dentista"))
        check("remarca o dentista para outro dia", Change(true, "dentista"))
        check("muda o curso para amanhã das 14h às 17h", Change(true, "curso", to = NewTime(dec(28), at(14), 180)))
    }

    @Test
    fun `o que nao e da agenda`() {
        listOf(
            "cancela", "cancela isso", "cancela tudo", "muda a música", "passa a música", "apaga o histórico", "tira uma foto",
            "troca de música", "muda a cor", "marque dentista amanhã às 10h", "passa pra próxima", "apaga a luz", "mude o nome", "muda para o Spotify",
            "passe manteiga",
        ).forEach { check(it, null) }
        fun parsed(phrase: String) = CommandParser.parse(phrase, now)
        assertEquals(Command.Cancel, parsed("cancela"))
        assertTrue(parsed("cancela o alarme das 7") is Command.Clock)
        assertTrue(parsed("adia o alarme") is Command.Clock)
        assertTrue(parsed("muda o volume para 50%") is Command.Volume)
        assertEquals(Command.Next, parsed("passa a música"))
        assertTrue(parsed("Me passa a agenda de amanhã") is Command.ReadDay)
        assertTrue(parsed("Remarque dentista para sexta") is Command.Reschedule)
    }

    private val dentist = event(1, "Dentista", dec(31).atTime(15, 0))
    private val meeting = event(2, "Reunião com a Ana", dec(28).atTime(10, 0))
    private val boss = event(3, "Reunião com o Paulo", dec(30).atTime(9, 0), 30)
    private val therapy = (0L..3L).map { event(4, "Terapia", dec(29).atTime(18, 0).plusWeeks(it), 50).copy(repeats = true) }
    private val holiday = Agenda.Event(5, "Folga", jan(4).atStartOfDay(), jan(5).atStartOfDay(), true)
    private val family = event(6, "Aniversário", jan(2).atTime(19, 0)).copy(mine = false)
    private val all = listOf(meeting, therapy[0], boss, dentist, family, holiday) + therapy.drop(1)

    private fun event(id: Long, title: String, start: LocalDateTime, minutes: Long = 60) =
        Agenda.Event(id, title, start, start.plusMinutes(minutes), false)

    private fun talk(phrase: String, guests: Boolean = false) = ChangeDialog(
        ChangeParser.parse(phrase, now)!!, { from, to -> all.filter { it.start < to && it.end > from }.sortedBy { it.start } }, { guests },
    )

    @Test
    fun `desmarca so depois do sim`() {
        val sure = talk("Desmarque o dentista")
        assertEquals(Turn.Ask("Dentista, quinta, dia 31, às 15h. Posso desmarcar?"), sure.open(now))
        assertEquals(Turn.Drop("Pronto, desmarquei.", dentist), sure.answer("Pode desmarcar", now))
        listOf("não", "não cancela", "deixa", "melhor não, ok", "pode deixar").forEach {
            assertEquals(it, Turn.Stop("Tudo bem, não desmarquei."), talk("Desmarque o dentista").apply { open(now) }.answer(it, now))
        }
        assertTrue(talk("cancela o dentista").apply { open(now) }.answer("sim, pode cancelar", now) is Turn.Drop)
        // Sozinho, "cancela" tanto confirma quanto desiste.
        val unsure = talk("cancela o dentista").apply { open(now) }
        assertEquals("Não entendi. Dentista, quinta, dia 31, às 15h. Posso desmarcar?", unsure.answer("cancela", now).text)
        assertTrue(unsure.answer(null, now) is Turn.Stop)
    }

    @Test
    fun `remarca so depois do sim`() {
        val talk = talk("Remarque o dentista para sexta às 16h")
        assertEquals("Dentista, de quinta, dia 31, às 15h, para sexta, dia 1 de janeiro, às 16h. Posso remarcar?", talk.open(now).text)
        assertEquals("Dentista, de quinta, dia 31, às 15h, para sexta, dia 1 de janeiro, às 17h. Posso remarcar?", talk.answer("não, às 17h", now).text)
        assertEquals(Turn.Move("Pronto, remarquei.", dentist, jan(1).atTime(17, 0), jan(1).atTime(18, 0)), talk.answer("sim", now))
        assertTrue(talk("remarque o dentista para sexta").apply { open(now) }.answer("cancela", now) is Turn.Stop)
        assertEquals("Dentista, quinta, dia 31, das 15h para as 16h. Posso remarcar?", talk("adia o dentista em uma hora").open(now).text)
        // Sem "para", o dia que não bate com a agenda é o novo.
        assertEquals(
            "Dentista, de quinta, dia 31, às 15h, para sexta, dia 1 de janeiro, às 16h. Posso remarcar?",
            talk("remarque o dentista na sexta às 16h").open(now).text,
        )
        // A duração original continua.
        val short = talk("remarca a reunião com o Paulo para as 11h").apply { open(now) }
        assertEquals(dec(30).atTime(11, 30), (short.answer("pode", now) as Turn.Move).end)
    }

    @Test
    fun `pergunta para quando`() {
        val talk = talk("remarcar o dentista")
        assertEquals("Dentista, quinta, dia 31, às 15h. Para quando?", talk.open(now).text)
        assertEquals("Dentista, quinta, dia 31, das 15h para as 16h. Posso remarcar?", talk.answer("quatro", now).text)
        assertEquals("Dentista já está nesse horário. Para quando?", talk("remarca o dentista para quinta").open(now).text)
        assertEquals("Esse horário já passou. Para quando?", talk("remarca o dentista para hoje às 9h").open(now).text)
        assertEquals(Turn.Stop("Tudo bem, não remarquei."), talk("remarcar o dentista").apply { open(now) }.answer("deixa pra lá", now))
        assertTrue(
            "Nesse horário você já tem Reunião com a Ana. Remarco mesmo assim?" in talk("remarca o dentista para amanhã às 10h").open(now).text,
        )
    }

    @Test
    fun `na duvida pergunta qual`() {
        val talk = talk("cancela a reunião")
        val list = "Reunião com a Ana, amanhã, segunda, dia 28, às 10h; Reunião com o Paulo, quarta, dia 30, às 9h"
        assertEquals("Você tem: $list. Qual deles?", talk.open(now).text)
        assertEquals("Reunião com o Paulo, quarta, dia 30, às 9h. Posso desmarcar?", talk.answer("a do Paulo", now).text)
        fun pick(said: String) = (talk("cancela a reunião").apply { open(now) }.apply { answer(said, now) }.answer("sim", now) as? Turn.Drop)?.event
        assertEquals(meeting, pick("a primeira"))
        assertEquals(boss, pick("o segundo"))
        assertEquals(meeting, pick("a de segunda"))
        assertEquals(meeting, pick("a segunda"))
        assertEquals(boss, pick("quarta-feira"))
        assertEquals(meeting, pick("às 10"))
        assertEquals(boss, pick("a última"))
        assertNull(pick("nenhuma"))
        assertEquals("Qual compromisso?", talk("desmarcar compromisso").open(now).text)
        val asked = talk("desmarcar compromisso").apply { open(now) }
        assertEquals("Dentista, quinta, dia 31, às 15h. Posso desmarcar?", asked.answer("o dentista", now).text)
        assertTrue(talk("cancela todos os compromissos de amanhã").open(now).text.startsWith("Reunião com a Ana, amanhã"))
        assertTrue(talk("cancela meu próximo compromisso").open(now).text.startsWith("Reunião com a Ana"))
    }

    @Test
    fun `quando nao encontra`() {
        assertEquals(Turn.Stop("Não encontrei cinema nos próximos 6 meses."), talk("cancela o cinema").open(now))
        assertEquals(
            "Não encontrei dentista na quarta, dia 30. Dentista, quinta, dia 31, às 15h. Posso desmarcar?",
            talk("cancela o dentista de quarta").open(now).text,
        )
        assertEquals(
            "Não encontrei cinema na quarta, dia 30. Você tem: Reunião com o Paulo, quarta, dia 30, às 9h. Qual deles?",
            talk("cancela o cinema de quarta").open(now).text,
        )
        assertTrue(talk("cancela o compromisso de hoje").open(now) is Turn.Stop)
    }

    @Test
    fun `repetidos, dia inteiro, de outra pessoa e com convidados`() {
        assertEquals(
            "Terapia, terça, dia 29, às 18h. Ele se repete. Desmarco só o desse dia ou todos daqui para a frente?",
            talk("cancela a terapia").open(now).text,
        )
        fun scope(said: String) = talk("cancela a terapia").apply { open(now) }.answer(said, now)
        listOf("só esse", "só o desse dia", "não, só esse", "cancela só esse").forEach { assertEquals(it, therapy[0], (scope(it) as? Turn.Drop)?.event) }
        listOf("não", "não desmarque esse", "nenhum", "deixa", "cancela", "deixa só esse").forEach { assertEquals(it, Turn.Stop("Tudo bem, não desmarquei."), scope(it)) }
        listOf("sim", "pode", "não todos", "todos, não só esse").forEach { assertTrue(it, scope(it).text.startsWith("Não entendi.")) }
        listOf("todos", "todos daqui para a frente", "cancela todos", "todas").forEach {
            assertEquals(it, "Terapia se repete. O próximo é na terça, dia 29. Posso desmarcar esse e todos os seguintes?", scope(it).text)
        }
        val every = talk("cancela a terapia de toda terça")
        assertTrue("todos os seguintes" in every.open(now).text)
        assertEquals(Turn.DropAll("Pronto, desmarquei todos.", therapy[0]), every.answer("sim", now))
        assertTrue(talk("cancela todas as terapias").apply { open(now) }.answer("não", now) is Turn.Stop)
        assertTrue(talk("cancela o dentista para sempre").apply { open(now) }.answer("sim", now) is Turn.Drop)
        assertTrue("eu mudo só o desse dia" in talk("remarca a terapia para quarta às 18h").open(now).text)
        // De todo dia da semana, mas o de hoje já passou: vale do próximo em diante.
        val late = dec(29).atTime(20, 0)
        assertEquals(therapy[1], (talk("cancela todas as terapias").apply { open(late) }.answer("sim", late) as Turn.DropAll).event)
        assertEquals(therapy[1], (talk("cancela a terapia do dia 5").apply { open(now) }.answer("sim", now) as Turn.Drop).event)
        assertTrue(talk("cancela a folga").open(now) is Turn.Ask)
        assertTrue(talk("remarca a folga para amanhã").open(now) is Turn.Stop)
        assertTrue(talk("cancela o aniversário").open(now) is Turn.Stop)
        assertTrue("convidados" in talk("cancela o dentista", guests = true).open(now).text)
    }
}
