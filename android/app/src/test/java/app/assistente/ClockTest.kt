package app.assistente

import java.time.DayOfWeek
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockTest {
    /** Segunda-feira, 28 de dezembro de 2026, 10h. */
    private val now = LocalDateTime.of(2026, 12, 28, 10, 0)
    private val night = now.withHour(22)
    private val monday = now.toLocalDate()

    private fun order(text: String, at: LocalDateTime = now) = (CommandParser.parse(text, at) as? Command.Clock)?.order

    private fun alarm(
        hour: Int, minute: Int, vararg texts: String, days: Set<DayOfWeek> = emptySet(), date: LocalDate? = null, label: String? = null,
        at: LocalDateTime = now,
    ) = texts.forEach {
        val found = order(it, at) as? ClockOrder.Alarm
        assertEquals(it, ClockOrder.Alarm(LocalTime.of(hour, minute), days, date, label), found?.copy(waking = false))
    }

    private fun timer(seconds: Int?, vararg texts: String, label: String? = null) =
        texts.forEach { assertEquals(it, ClockOrder.Timer(seconds, label), order(it)) }

    @Test
    fun `marca alarmes`() {
        alarm(7, 0, "Coloque um alarme para as 7h", "alarme às 7", "Me acorde às sete", "Põe o despertador para as 7 da manhã", "Marca um alarme pras 7 horas", "Hey Jarvis, quero acordar às 7:00, por favor", "programe o despertador às sete horas", "ativa o alarme das 7")
        alarm(6, 30, "Me acorda às 6 e meia", "alarme 6:30", "me desperte às seis e trinta", "despertador para 6h30", "Alarme para as 06:30", "crie um alarme para seis e meia da manhã")
        alarm(18, 45, "alarme às 18:45", "Alarme às 6 e 45 da tarde", "alarme para dezoito e quarenta e cinco", "Alarme para quinze para as sete da noite")
        alarm(12, 0, "alarme ao meio-dia", "Coloca um alarme para o meio dia")
        alarm(0, 30, "alarme à meia-noite e meia", "me acorde à meia noite e trinta")
        alarm(6, 0, "Me acorde amanhã às 6", "alarme para amanhã às seis da manhã", "me acorda amanhã de manhã às 6 horas", date = monday.plusDays(1))
        alarm(11, 0, "Me acorde daqui a uma hora", "alarme daqui a 60 minutos", date = monday)
        alarm(10, 1, "me acorde em 30 segundos", date = monday)
    }

    @Test
    fun `hora sem periodo`() {
        alarm(15, 0, "alarme às 3", "alarme às três da tarde")
        alarm(3, 0, "alarme às 3", at = night)
        alarm(3, 0, "me acorde às 3", "alarme às 3 da madrugada", "alarme às 03:00")
        alarm(19, 0, "alarme hoje às 7", date = monday)
        alarm(7, 0, "alarme às 7", at = night)
        alarm(20, 0, "alarme às 8 da noite")
    }

    @Test
    fun `alarmes que se repetem`() {
        val work = setOf(MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY)
        alarm(6, 0, "alarme todo dia às 6", "Me acorde todos os dias às 6 da manhã", days = DayOfWeek.entries.toSet())
        alarm(6, 0, "alarme de segunda a sexta às 6", "me acorde nos dias de semana às 6", "alarme às 6 de segunda-feira a sexta-feira", "alarme todos os dias úteis às 6", days = work)
        alarm(9, 0, "me acorde às 9 nos fins de semana", "alarme às 9 todo fim de semana", "alarme sábado e domingo às 9", "me acorde no sábado e no domingo às 9", days = setOf(SATURDAY, SUNDAY))
        alarm(7, 15, "alarme toda terça e quinta às 7h15", "alarme às terças e quintas às 7 e 15", days = setOf(TUESDAY, THURSDAY))
        assertEquals("de segunda a sexta", ClockTalk.repeats(work))
        assertEquals("terça e quinta", ClockTalk.repeats(setOf(THURSDAY, TUESDAY)))
        assertEquals("todo dia", ClockTalk.repeats(DayOfWeek.entries.toSet()))
    }

    @Test
    fun `nome do alarme e o que falta`() {
        alarm(20, 0, "Coloque um alarme às 20h para tomar o remédio", "alarme para tomar o remédio às 20 horas", label = "Tomar o remédio")
        assertEquals(ClockOrder.Alarm(), order("coloca um alarme"))
        assertEquals(ClockOrder.Alarm(date = monday.plusDays(1), waking = true), order("me acorda amanhã"))
        val wake = order("me acorda amanhã") as ClockOrder.Alarm
        assertEquals(LocalTime.of(6, 30), ClockParser.complete(wake, "seis e meia", now).time)
        assertEquals(monday.plusDays(1), ClockParser.complete(wake, "às 7", now).date)
        assertEquals(LocalTime.of(7, 0), ClockParser.complete(ClockOrder.Alarm(), "sete", now).time)
        assertNull(ClockParser.complete(ClockOrder.Alarm(), "sei lá", now).time)
        assertEquals(300, ClockParser.complete(ClockOrder.Timer(), "cinco").seconds)
        assertEquals(300, ClockParser.complete(ClockOrder.Timer(), "5 minutos").seconds)
        assertNull(ClockParser.complete(ClockOrder.Timer(), "sei lá").seconds)
    }

    @Test
    fun `primeiro toque`() {
        assertEquals(monday.plusDays(1).atTime(7, 0), ClockOrder.Alarm(LocalTime.of(7, 0)).first(now))
        assertEquals(monday.atTime(19, 0), ClockOrder.Alarm(LocalTime.of(19, 0)).first(now))
        assertEquals(monday.plusWeeks(1).atTime(7, 0), ClockOrder.Alarm(LocalTime.of(7, 0), setOf(MONDAY)).first(now))
        assertNull(ClockOrder.Alarm().first(now))
        assertEquals("amanhã, às 7h", ClockTalk.moment(monday.plusDays(1).atTime(7, 0), now))
        assertEquals("hoje, às 19h30", ClockTalk.moment(monday.atTime(19, 30), now))
    }

    @Test
    fun `timers`() {
        timer(600, "timer de 10 minutos", "Coloque um timer de dez minutos", "Coloca 10 minutos no timer", "me avise daqui a 10 minutos", "conta 10 minutos", "inicia um cronômetro de 10 min", "Me avisa em 10 minutos")
        timer(5400, "timer de uma hora e meia", "timer de 1 hora e 30 minutos", "temporizador de 1h30", "timer de 90 minutos")
        timer(1800, "timer de meia hora")
        timer(45, "timer de quarenta e cinco segundos")
        timer(150, "timer de 2 minutos e meio", "timer de dois minutos e trinta segundos")
        timer(2400, "Coloque um timer de 40 minutos para o bolo", label = "Bolo")
        timer(null, "coloca um timer")
        assertEquals("1 hora e 30 minutos", ClockTalk.length(5400))
        assertEquals("1 minuto e 5 segundos", ClockTalk.length(65))
    }

    @Test
    fun `consulta e desliga`() {
        listOf("Qual é o meu próximo alarme?", "tenho algum alarme para amanhã", "Que horas eu vou acordar amanhã?", "quais são os meus alarmes", "próximo alarme")
            .forEach { assertEquals(it, ClockOrder.NextAlarm, order(it)) }
        listOf("Desliga o alarme", "para o alarme", "Cancele o próximo alarme", "desligue o despertador").forEach { assertEquals(it, ClockOrder.StopAlarm(), order(it)) }
        listOf("Cancela o alarme das 7", "apague o alarme das sete horas").forEach { assertEquals(it, ClockOrder.StopAlarm(LocalTime.of(7, 0)), order(it)) }
        listOf("para o timer", "cancela o cronômetro").forEach { assertEquals(it, ClockOrder.StopTimer, order(it)) }
        listOf("soneca", "adia o alarme").forEach { assertEquals(it, ClockOrder.Snooze, order(it)) }
    }

    @Test
    fun `nao confunde com outros pedidos`() {
        listOf(
            "marque conserto do despertador na quinta às 15h", "marque dentista na quinta às 15h", "me lembre de tomar remédio às 8 da noite",
            "Quem inventou o despertador?", "qual o melhor alarme para casa", "toca Alarme", "pausa a música", "que horas são", "o que tenho amanhã",
            "para a música", "conta uma história", "abre o relógio", "me chama um táxi",
        ).forEach { assertTrue(it, CommandParser.parse(it, now) !is Command.Clock) }
    }

    @Test
    fun `abre apps`() {
        mapOf(
            "Abra o WhatsApp" to "WhatsApp", "abre o aplicativo do Banco do Brasil" to "Banco do Brasil", "Abrir a câmera, por favor" to "câmera",
            "entra no Instagram" to "Instagram", "abre o relógio pra mim" to "relógio", "Hey Jarvis, abre o Spotify" to "Spotify",
        ).forEach { (text, name) -> assertEquals(text, Command.OpenApp(name), CommandParser.parse(text, now)) }
        assertTrue(CommandParser.parse("abre a agenda", now) is Command.ReadDay)
        val labels = listOf("WhatsApp", "WhatsApp Business", "YouTube", "YouTube Music", "Nubank", "Google Maps", "BB", "Mercado Livre", "Mercado Pago", "Relógio", "Uber", "iFood", "Gmail")
        mapOf(
            "whatsapp" to "WhatsApp", "What's App" to "WhatsApp", "youtube" to "YouTube", "youtube music" to "YouTube Music", "nu bank" to "Nubank",
            "maps" to "Google Maps", "Mercado Livre" to "Mercado Livre", "i food" to "iFood", "relogio" to "Relógio", "o uber" to "Uber", "Netflix" to null, "porta" to null,
        ).forEach { (said, label) -> assertEquals(said, label, Apps.best(said, labels)) }
    }

    @Test
    fun `muda um alarme`() {
        val now = LocalDateTime.of(2026, 12, 31, 13, 35)
        fun change(said: String) = (ClockParser.parse(said, now) as ClockOrder.ChangeAlarm).let { it.old to it.new.time }
        assertEquals(LocalTime.of(14, 0) to LocalTime.of(15, 0), change("mudar o alarme de 14 para 15 horas"))
        assertEquals(LocalTime.of(14, 0) to LocalTime.of(15, 30), change("mude o alarme das 14 horas para as 15 e meia"))
        assertEquals(null to LocalTime.of(18, 0), change("altera o alarme para as 18 horas"))
        assertEquals(null to null, change("muda o meu alarme"))
        fun near(said: String, from: Int) = (ClockParser.parse(said, now) as ClockOrder.ChangeAlarm).near(LocalTime.of(from, 0)).time
        assertEquals(LocalTime.of(8, 0), near("mude o alarme das 7 para as 8", 7))
        assertEquals(LocalTime.of(20, 0), near("mude o alarme das 7 para as 8 da noite", 7))
        assertEquals(LocalTime.of(15, 0), near("adiar o alarme para as 3", 14))
        assertEquals(LocalTime.of(20, 0), near("mude o alarme para as 20 horas", 7))
        assertTrue(ClockParser.parse("adicione um alarme às 9 da manhã", now) is ClockOrder.Alarm)
    }
}
