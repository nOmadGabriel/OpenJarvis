package app.assistente

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Compromisso ainda em conversa: o que falta fica nulo. */
data class Draft(
    val title: String? = null,
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val minutes: Long = DEFAULT_MINUTES,
    /** "Segunda" dito numa segunda: vale hoje se a hora ainda não passou, ou a semana seguinte. */
    val weekdayIsToday: Boolean = false,
    val repeat: Repeat? = null,
) {
    val needsDate get() = date == null && repeat?.needsDate != false

    /** Sem dia, usa hoje ou, se a hora já passou, amanhã. */
    fun start(now: LocalDateTime): LocalDateTime? {
        val at = time ?: return null
        if (repeat != null) return if (needsDate) null else repeat.first(date, at, now)
        if (date == null) return now.toLocalDate().atTime(at).let { if (it > now) it else it.plusDays(1) }
        val start = date.atTime(at)
        return if (weekdayIsToday && start <= now) start.plusWeeks(1) else start
    }

    companion object {
        const val DEFAULT_MINUTES = 60L
    }
}

/** Entende título, dia, hora e duração em frases como "marque dentista na quinta às 15h". */
object AppointmentParser {
    private val BRAZIL = Locale.forLanguageTag("pt-BR")
    private val WORDS = listOf(
        "zero", "uma?", "dois|duas", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze",
        "treze", "quatorze|catorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove", "vinte",
        "vinte e uma?", "vinte e (?:dois|duas)", "vinte e tres", "vinte e quatro", "vinte e cinco", "vinte e seis",
        "vinte e sete", "vinte e oito", "vinte e nove", "trinta", "trinta e um",
    )
    private val WORD_REGEX = WORDS.map(::Regex)
    internal val NUMBER = "(?:\\d{1,2}|" + WORDS.asReversed().joinToString("|") + ")"
    internal val MONTHS = Month.entries.map { fold(it.getDisplayName(TextStyle.FULL, BRAZIL)) }
    internal val WEEKDAYS = listOf("segunda", "terca", "quarta", "quinta", "sexta", "sabado", "domingo")

    private val trigger = Regex(
        "^(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?(?:voce )?(?:pode |quero |preciso )?(?:" +
            "(?:marca|marcar|marque|agenda|agendar|agende)(?: (?:ai|pra mim|para mim))?(?: na (?:minha )?agenda)?" +
            "|me (?:lembra|lembre|lembrar) (?:de |do |da |que )?" +
            "|(?:cria|criar|crie|adiciona|adicionar|adicione|anota|anotar|anote|coloca|colocar|coloque|bota|poe|ponha)" +
            "(?= .*\\b(?:agenda|compromisso|evento)\\b)" +
            ")\\b",
    )
    private val inAgenda = Regex("\\b(?:na|no|em) (?:minha |meu )?(?:agenda|calendario)\\b")
    private val generic = Regex("^(?:(?:um|uma|o|a) )?(?:novo )?(?:compromisso|evento)(?: (?:de|do|da|chamado|para))?(?= (?!com)|$)")
    private val edges = Regex("^(?:(?:um|uma|de|do|da|para|pra|que) )+|(?: (?:para|pra|de|no|na|em|e|por favor))+$")

    private val before = "(?:(?:para|pra|no|na|nesta|nessa|neste|nesse|em|de|do|da|essa|esta|o|a) )*"
    private val clock = "($NUMBER)(?:(?: ?: ?|h| h\\b| horas?\\b)(?: ?(?:e )?($NUMBER|meia)\\b)?| e ($NUMBER|meia)\\b)?"
    private val range = Regex("\\b(?:das?|entre) $clock(?: horas?)? (?:as?|ate as?|e) $clock(?: horas?)?\\b")
    private val quarterTo = Regex("\\b(?:as )?(?<!dia )(5|10|15|20|25|cinco|dez|quinze|vinte)(?: minutos)? (?:para|pra) as? ($NUMBER)\\b")
    private val noon = Regex("\\b(?:ao |a )?meio dia(?: (e meia))?\\b")
    private val timed = Regex("\\b(?:as|pelas|a partir das|por volta das|umas) $clock(?: horas?\\b)?(?![0-9/])")
    private val bareTime = Regex(
        "\\b(?:a )?($NUMBER)(?: ?: ?(\\d{2})\\b| ?h ?(\\d{2})?\\b| horas?\\b(?: e ($NUMBER|meia)\\b)?" +
            "|(?: e (meia))?(?= (?:da|de) (?:manha|tarde|noite|madrugada)\\b))",
    )
    private val period = Regex("\\b(?:da|de|a|pela) (manha|tarde|noite|madrugada)\\b")
    private val duration = Regex(
        "\\b(?:por|durante|com duracao de) (?:(meia hora)|($NUMBER) (?:(minutos?)|horas?(?: (e meia))?))\\b",
    )

    private val dayMonth = Regex("\\b$before(?:dia )?($NUMBER|primeiro) de (${MONTHS.joinToString("|")})(?: de (\\d{4}))?\\b")
    private val slashed = Regex("\\b$before(?:dia )?(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}))?\\b")
    private val dayOnly = Regex("\\b${before}dia ($NUMBER|primeiro)\\b")
    private val relative = Regex("\\b$before(depois de amanha|amanha|hoje)\\b")
    private val inDays = Regex("\\bdaqui a ($NUMBER) dias?\\b")
    private val weekday = Regex("\\b$before(proxima |proximo )?(${WEEKDAYS.joinToString("|")})(?: feira)?( que vem)?\\b")

    private val refuse = Regex("\\b(?:nao|cancela\\w*|cancele|deixa|esquece|esqueca|nada|nem|negativo|pare)\\b")
    private val accept = Regex(
        "\\b(?:sim|pode|isso|confirm\\w*|ok|okay|claro|certo|perfeito|beleza|marca|marque|positivo|exato|exatamente)\\b",
    )

    /** Nulo se a frase não pede para marcar algo. */
    fun parse(spoken: String, now: LocalDateTime): Draft? {
        val text = Text(spoken)
        text.take(trigger) ?: return null
        text.take(inAgenda)
        val repeat = RepeatParser.take(text, now)
        val since = if (repeat == null) null else RepeatParser.start(text, now).second
        return details(text, now, answer = false).let { it.copy(title = title(text), date = it.date ?: since, repeat = repeat) }
    }

    /** Completa ou corrige o rascunho com a resposta a uma pergunta. */
    fun complete(draft: Draft, spoken: String, now: LocalDateTime): Draft {
        val text = Text(spoken)
        val once = draft.repeat != null && RepeatParser.onlyOnce(text)
        val said = if (once) null else RepeatParser.take(text, now)
        val (since, from) = if (once || said == null && draft.repeat == null) false to null else RepeatParser.start(text, now)
        val found = details(text, now, answer = draft.title != null).let { it.copy(date = it.date ?: from) }
        val date = found.date ?: draft.date ?: if (once) draft.start(now)?.toLocalDate() else null
        val repeat = when {
            once -> null
            // Só um novo fim ou um novo dia: o resto da repetição continua.
            said != null -> said
            found.date != null && !since && draft.repeat?.days.orEmpty().isNotEmpty() -> draft.repeat!!.copy(days = setOf(found.date.dayOfWeek))
            else -> draft.repeat
        }
        return draft.copy(
            title = draft.title ?: title(text),
            date = date,
            time = found.time ?: draft.time,
            minutes = if (found.minutes != Draft.DEFAULT_MINUTES) found.minutes else draft.minutes,
            weekdayIsToday = if (found.date != null) found.weekdayIsToday else draft.weekdayIsToday,
            repeat = repeat,
        )
    }

    /** Um dia sozinho, como em "o que tenho amanhã". */
    fun day(spoken: String, now: LocalDateTime): LocalDate? = date(Text(spoken), now)?.first

    /** Verdadeiro para sim, falso para não, nulo se não deu para saber. Na dúvida, "não" vence. */
    fun confirmation(spoken: String): Boolean? {
        val folded = Text(spoken).folded
        return if (refuse.containsMatchIn(folded)) false else if (accept.containsMatchIn(folded)) true else null
    }

    internal fun details(text: Text, now: LocalDateTime, answer: Boolean): Draft {
        var minutes = Draft.DEFAULT_MINUTES
        text.take(duration)?.let { (half, amount, unit, andHalf) ->
            minutes = when {
                half.isNotEmpty() -> 30
                unit.isNotEmpty() -> number(amount)!!.toLong()
                else -> number(amount)!! * 60L + if (andHalf.isNotEmpty()) 30 else 0
            }.coerceAtLeast(5)
        }
        // O período vem antes por valer para a hora em qualquer lugar da frase, mas só sai do texto depois.
        val part = period.find(text.folded)?.groupValues?.get(1)
        var time: LocalTime? = null
        val between = text.take(range)
        if (between != null) {
            time = time(between[0], between[1] + between[2], part)
            val end = time(between[3], between[4] + between[5], part)
            if (time != null && end != null) {
                val span = (end.toSecondOfDay() - time.toSecondOfDay()) / 60L
                minutes = if (span > 0) span else span + 24 * 60
            }
        }
        if (time == null) {
            time = text.take(quarterTo)?.let { (less, hour) -> time(hour, "", part)?.minusMinutes(number(less)!!.toLong()) }
                ?: text.take(noon)?.let { (half) -> LocalTime.of(12, if (half.isEmpty()) 0 else 30) }
                ?: text.take(timed)?.let { time(it[0], it[1] + it[2], part) }
                ?: text.take(bareTime)?.let { time(it[0], it[1] + it[2] + it[3] + it[4], part) }
        }
        text.take(period)
        val day = date(text, now)
        if (time == null && day == null && answer) {
            time = Regex(clock).matchEntire(text.folded.trim())?.groupValues?.let { time(it[1], it[2] + it[3], part) }
        }
        return Draft(null, day?.first, time, minutes, day?.second ?: false)
    }

    private fun time(hour: String, minute: String, part: String?): LocalTime? {
        val said = number(hour) ?: return null
        val minutes = if (minute.isEmpty()) 0 else if (minute == "meia") 30 else number(minute) ?: return null
        val afternoon = when (part) {
            "tarde", "noite" -> said in 1..11
            // Sem dizer o período, 1 a 6 costuma ser à tarde. "06:00" escrito com zero fica de manhã.
            null -> said in 1..6 && !hour.startsWith("0")
            else -> false
        }
        val value = if (afternoon) said + 12 else said
        return if (value in 0..23 && minutes in 0..59) LocalTime.of(value, minutes) else null
    }

    /** O dia e se ele veio de um dia da semana igual ao de hoje. */
    internal fun date(text: Text, now: LocalDateTime): Pair<LocalDate, Boolean>? {
        val today = now.toLocalDate()
        val exact = text.take(dayMonth)?.let { (day, month, year) ->
            yearly(number(day), MONTHS.indexOf(month) + 1, year, today)
        } ?: text.take(slashed)?.let { (day, month, year) ->
            yearly(day.toInt(), month.toInt(), year, today)
        } ?: text.take(dayOnly)?.let { (day) ->
            (0L..12L).firstNotNullOfOrNull { ahead ->
                val month = today.withDayOfMonth(1).plusMonths(ahead)
                make(month.year, month.monthValue, number(day))?.takeIf { it >= today }
            }
        }
        val near = text.take(relative)?.let { (word) ->
            today.plusDays(if (word == "hoje") 0 else if (word == "amanha") 1 else 2)
        } ?: text.take(inDays)?.let { (days) -> number(days)?.let { today.plusDays(it.toLong()) } }
        val named = text.take(weekday)?.let { (next, name, coming) ->
            val day = DayOfWeek.of(WEEKDAYS.indexOf(name) + 1)
            if (next.isEmpty() && coming.isEmpty() && day == today.dayOfWeek) {
                today to true
            } else {
                today.with(TemporalAdjusters.next(day)) to false
            }
        }
        return exact?.let { it to false } ?: near?.let { it to false } ?: named
    }

    private fun yearly(day: Int?, month: Int, year: String, today: LocalDate): LocalDate? {
        if (year.isNotEmpty()) return make(year.toInt(), month, day)
        return make(today.year, month, day)?.takeIf { it >= today } ?: make(today.year + 1, month, day)
    }

    private fun make(year: Int, month: Int, day: Int?) =
        day?.let { runCatching { LocalDate.of(year, month, it) }.getOrNull() }

    internal fun number(said: String): Int? = when {
        said == "primeiro" -> 1
        said.firstOrNull()?.isDigit() == true -> said.toInt()
        else -> WORD_REGEX.indexOfFirst { it.matches(said) }.takeIf { it >= 0 }
    }

    private fun title(text: Text): String? {
        text.trimTo(generic)
        text.trimTo(edges)
        return text.original.trim().replaceFirstChar { it.titlecase(BRAZIL) }.ifEmpty { null }
    }

    internal fun fold(text: String) = buildString(text.length) {
        for (c in text) append(Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0].lowercaseChar())
    }

    /** Texto original e sua versão sem acentos, com os mesmos índices. Cada trecho entendido sai dos dois. */
    internal class Text(spoken: String) {
        var original = tidy(spoken.map { if (it.isLetterOrDigit() || it == ':' || it == '/') it else ' ' }.joinToString(""))
            private set
        val folded get() = fold(original)

        /** Todos os grupos, começando pelo trecho inteiro, sem tirar nada do texto. */
        fun find(regex: Regex): List<String>? = regex.find(folded)?.groupValues

        fun take(regex: Regex): List<String>? {
            val match = regex.find(folded) ?: return null
            original = tidy(original.replaceRange(match.range, " "))
            return match.groupValues.drop(1)
        }

        fun change(regex: Regex, with: (MatchResult) -> String) {
            val match = regex.find(folded) ?: return
            original = tidy(original.replaceRange(match.range, with(match)))
        }

        /** Tira o trecho de [from] até antes de [to]. */
        fun cut(from: Int, to: Int = original.length, with: String = "") {
            original = tidy(original.replaceRange(from, to, " $with "))
        }

        fun trimTo(regex: Regex) {
            while (true) {
                val match = regex.find(folded)?.takeIf { it.value.isNotEmpty() } ?: return
                original = tidy(original.replaceRange(match.range, " "))
            }
        }

        private fun tidy(text: String) = text.trim().replace(Regex(" +"), " ")
    }
}

/** Frases de data e hora para falar e mostrar. */
object Say {
    private val BRAZIL = Locale.forLanguageTag("pt-BR")

    fun time(time: LocalTime) = if (time.minute == 0) "${time.hour}h" else "%dh%02d".format(time.hour, time.minute)

    fun at(time: LocalTime) = (if (time.hour in 0..1) "à " else "às ") + time(time)

    fun month(date: LocalDate): String = date.month.getDisplayName(TextStyle.FULL, BRAZIL)

    /** O dia no meio de uma frase: "amanhã, segunda, dia 28" ou "na sexta, dia 1 de janeiro". */
    fun onDay(date: LocalDate, today: LocalDate): String {
        val near = date == today || date == today.plusDays(1)
        return (if (near) "" else if (date.dayOfWeek >= DayOfWeek.SATURDAY) "no " else "na ") + day(date, today)
    }

    /** As três linhas que a coruja escreve no quadro. */
    fun board(title: String, start: LocalDateTime, repeat: Repeat? = null): List<String> {
        val day = start.dayOfWeek.getDisplayName(TextStyle.FULL, BRAZIL).removeSuffix("-feira")
        return listOf(title, "$day, ${start.dayOfMonth}/${start.monthValue}, ${time(start.toLocalTime())}", repeat?.say(start.toLocalDate()) ?: "aviso 1 hora antes")
    }

    fun day(date: LocalDate, today: LocalDate): String {
        val name = date.dayOfWeek.getDisplayName(TextStyle.FULL, BRAZIL).removeSuffix("-feira")
        val month = if (date.month == today.month && date.year == today.year) {
            ""
        } else {
            " de ${month(date)}"
        }
        val year = if (date.year > today.year && date >= today.plusMonths(11)) " de ${date.year}" else ""
        val near = when (date) {
            today -> "hoje, "
            today.plusDays(1) -> "amanhã, "
            else -> ""
        }
        return "$near$name, dia ${date.dayOfMonth}$month$year"
    }
}

/** Conversa para marcar um compromisso. Só chega a [Turn.Save] depois de um "sim" claro. */
class AppointmentDialog(
    private var draft: Draft,
    /** Título do compromisso que já ocupa o horário, ou nulo. */
    private val conflict: (LocalDateTime, LocalDateTime) -> String?,
) {
    sealed interface Turn {
        val text: String

        data class Ask(override val text: String) : Turn
        data class Save(
            override val text: String, val title: String, val start: LocalDateTime, val end: LocalDateTime, val repeat: Repeat? = null,
        ) : Turn
        data class Stop(override val text: String) : Turn
    }

    private var misses = 0
    private var confirming = false

    fun open(now: LocalDateTime): Turn {
        val title = draft.title ?: return Turn.Ask("Qual é o compromisso?")
        val start = draft.start(now)
            ?: return Turn.Ask(if (draft.needsDate) "Para que dia e hora?" else "A que horas?")
        if (start <= now) {
            draft = draft.copy(time = null)
            return Turn.Ask("Esse horário já passou. Para que dia e hora?")
        }
        val repeat = draft.repeat
        if (repeat?.end(start.toLocalDate())?.isBefore(start.toLocalDate()) == true) {
            return Turn.Stop("O fim da repetição vem antes do começo, então não marquei.")
        }
        confirming = true
        val end = start.plusMinutes(draft.minutes)
        val until = if (draft.minutes == Draft.DEFAULT_MINUTES) "" else ", até ${Say.at(end.toLocalTime()).drop(2).trim()}"
        if (repeat != null) return repeated(title, repeat, start, until, now)
        val summary = "$title, ${Say.day(start.toLocalDate(), now.toLocalDate())}, ${Say.at(start.toLocalTime())}$until."
        val busy = conflict(start, end)
        return Turn.Ask(
            if (busy == null) "$summary Posso marcar?" else "$summary Nesse horário você já tem $busy. Marco mesmo assim?",
        )
    }

    private fun repeated(title: String, repeat: Repeat, start: LocalDateTime, until: String, now: LocalDateTime): Turn {
        val day = start.toLocalDate()
        val today = now.toLocalDate()
        val summary = "$title, ${repeat.say(day)}, ${Say.at(start.toLocalTime())}$until. " +
            "Começa ${Say.onDay(day, today)}, ${repeat.sayEnd(day)}."
        // Confere as primeiras vezes, e não só a primeira.
        for (date in repeat.dates(day).take(CHECKED)) {
            val at = date.atTime(start.toLocalTime())
            val busy = conflict(at, at.plusMinutes(draft.minutes)) ?: continue
            return Turn.Ask("$summary ${Say.onDay(date, today).replaceFirstChar(Char::uppercase)}, você já tem $busy nesse horário. Marco mesmo assim?")
        }
        return Turn.Ask("$summary Posso marcar?")
    }

    fun answer(text: String?, now: LocalDateTime): Turn {
        if (text == null) return missed(now)
        val before = draft
        val said = AppointmentParser.confirmation(text)
        if (confirming) {
            draft = AppointmentParser.complete(draft, text, now)
            if (draft.start(now) != before.start(now) || draft.minutes != before.minutes || draft.repeat != before.repeat) return advance(now)
            return when (said) {
                true -> save(now)
                false -> Turn.Stop("Tudo bem, não marquei.")
                null -> missed(now)
            }
        }
        // "Não" sozinho desiste; "não sei" e parecidos também não viram título.
        if (said == false && AppointmentParser.complete(Draft(title = ""), text, now) == Draft(title = "")) {
            return Turn.Stop("Tudo bem, não marquei.")
        }
        draft = AppointmentParser.complete(draft, text, now)
        return if (draft == before) missed(now) else advance(now)
    }

    private fun advance(now: LocalDateTime): Turn {
        misses = 0
        confirming = false
        return open(now)
    }

    private fun missed(now: LocalDateTime): Turn {
        misses++
        if (misses > 1) return Turn.Stop("Não entendi, então não marquei.")
        val question = open(now).text
        return Turn.Ask("Não entendi. $question")
    }

    private fun save(now: LocalDateTime): Turn {
        val start = draft.start(now)!!
        return Turn.Save("Pronto, marquei.", draft.title!!, start, start.plusMinutes(draft.minutes), draft.repeat)
    }

    private companion object {
        const val CHECKED = 8
    }
}
