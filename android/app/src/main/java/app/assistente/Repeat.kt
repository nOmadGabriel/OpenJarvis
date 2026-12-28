package app.assistente

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** De quanto em quanto tempo um compromisso se repete e até quando. */
data class Repeat(
    val unit: ChronoUnit,
    val every: Int = 1,
    /** Dias da semana. Vazio numa repetição semanal quer dizer o dia do primeiro compromisso. */
    val days: Set<DayOfWeek> = emptySet(),
    /** Só na mensal: 1 é "a primeira terça do mês"; -1, a última. */
    val week: Int? = null,
    val until: LocalDate? = null,
    val times: Int? = null,
    /** "Por 3 meses": conta a partir do primeiro. */
    val length: Pair<Int, ChronoUnit>? = null,
) {
    /** Falta saber em que dia cai. */
    val needsDate get() = unit != ChronoUnit.DAYS && days.isEmpty()

    /** O primeiro dia que serve, a partir de [date] e ainda por vir. */
    fun first(date: LocalDate?, at: LocalTime, now: LocalDateTime): LocalDateTime {
        val from = maxOf(date ?: now.toLocalDate(), now.toLocalDate())
        // O dia 29, 30 ou 31 pode demorar a existir de novo; 29 de fevereiro leva até 8 anos.
        return (0L..3000L).asSequence().map { from.plusDays(it) }.filter { falls(it, date ?: from) }.map { it.atTime(at) }.first { it > now }
    }

    /** Os dias em que cai, por no máximo um ano. */
    fun dates(start: LocalDate): Sequence<LocalDate> {
        val last = minOf(end(start) ?: LocalDate.MAX, start.plusYears(1))
        return generateSequence(start) { it.plusDays(1) }.takeWhile { it <= last }
            .filter { falls(it, start) && gap(start, it) % every == 0L }.take(times ?: Int.MAX_VALUE)
    }

    fun end(start: LocalDate): LocalDate? = until ?: length?.let { (amount, unit) -> start.plus(amount.toLong(), unit).minusDays(1) }

    private fun falls(date: LocalDate, start: LocalDate) = when {
        unit == ChronoUnit.DAYS -> true
        unit == ChronoUnit.WEEKS -> date.dayOfWeek in days.ifEmpty { setOf(start.dayOfWeek) }
        week != null -> date.dayOfWeek in days && date == date.with(TemporalAdjusters.dayOfWeekInMonth(week, date.dayOfWeek))
        else -> date.dayOfMonth == start.dayOfMonth && (unit == ChronoUnit.MONTHS || date.month == start.month)
    }

    private fun gap(start: LocalDate, date: LocalDate): Long {
        fun monday(day: LocalDate) = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return when (unit) {
            ChronoUnit.WEEKS -> ChronoUnit.WEEKS.between(monday(start), monday(date))
            ChronoUnit.MONTHS -> ChronoUnit.MONTHS.between(start.withDayOfMonth(1), date.withDayOfMonth(1))
            else -> unit.between(start, date)
        }
    }

    /** A regra no formato das agendas (RFC 5545). */
    fun rule(start: LocalDate, zone: ZoneId): String = buildString {
        append("FREQ=").append(
            when (unit) {
                ChronoUnit.DAYS -> "DAILY"
                ChronoUnit.WEEKS -> "WEEKLY"
                ChronoUnit.MONTHS -> "MONTHLY"
                else -> "YEARLY"
            },
        )
        if (every > 1) append(";INTERVAL=").append(every)
        if (unit == ChronoUnit.WEEKS) append(";BYDAY=").append(days.ifEmpty { setOf(start.dayOfWeek) }.sorted().joinToString(",") { it.name.take(2) })
        if (unit == ChronoUnit.MONTHS) {
            if (week == null) append(";BYMONTHDAY=").append(start.dayOfMonth) else append(";BYDAY=").append(week).append(days.first().name.take(2))
        }
        if (times != null) append(";COUNT=").append(times)
        end(start)?.let { append(";UNTIL=").append(utc(it.plusDays(1).atStartOfDay(zone).toEpochSecond() - 1)) }
    }

    /** "toda terça", "a cada 2 semanas, na terça", "todo dia 10". */
    fun say(start: LocalDate): String {
        val names = days.ifEmpty { setOf(start.dayOfWeek) }.sorted()
        val list = names.map { NAMES[it.ordinal] }.let { if (it.size == 1) it[0] else it.dropLast(1).joinToString(", ") + " e " + it.last() }
        val male = names.first() >= DayOfWeek.SATURDAY
        return when (unit) {
            ChronoUnit.DAYS -> if (every == 1) "todo dia" else if (every == 2) "dia sim, dia não" else "a cada $every dias"
            ChronoUnit.WEEKS -> when {
                every > 1 -> "a cada $every semanas, ${if (male) "no" else "na"} $list"
                names.size == 7 -> "todo dia"
                names == DayOfWeek.entries.take(5) -> "de segunda a sexta"
                else -> "${if (male) "todo" else "toda"} $list"
            }
            ChronoUnit.MONTHS -> when {
                week != null -> {
                    val place = if (week < 0) "últim" else listOf("primeir", "segund", "terceir", "quart")[week - 1]
                    val each = if (every == 1) "do mês" else "a cada $every meses"
                    if (male) "todo ${place}o $list $each" else "toda ${place}a $list $each"
                }
                every > 1 -> "a cada $every meses, no dia ${start.dayOfMonth}"
                else -> "todo dia ${start.dayOfMonth}"
            }
            else -> (if (every == 1) "todo ano" else "a cada $every anos") + ", em ${start.dayOfMonth} de ${Say.month(start)}"
        }
    }

    /** Até quando vai, para a pessoa conferir antes de dizer sim. */
    fun sayEnd(start: LocalDate): String {
        val last = end(start)
        return when {
            times != null -> "e se repete $times vezes"
            last == null -> "sem data para acabar"
            else -> "e vai até ${last.dayOfMonth} de ${Say.month(last)}" + if (last.year == start.year) "" else " de ${last.year}"
        } + if (unit == ChronoUnit.MONTHS && week == null && start.dayOfMonth > 28) ". Os meses sem dia ${start.dayOfMonth} ficam de fora" else ""
    }

    companion object {
        private val NAMES = listOf("segunda", "terça", "quarta", "quinta", "sexta", "sábado", "domingo")
        private val ends = Regex(";?\\b(?:UNTIL|COUNT)=[^;]*")

        private fun utc(second: Long): String =
            LocalDateTime.ofEpochSecond(second, 0, ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))

        /** A mesma regra, parando logo antes do compromisso que começa em [begin]. */
        fun stop(rule: String, begin: Long, allDay: Boolean): String {
            val last = utc(Math.floorDiv(begin, 1000L) - 1)
            return rule.replace(ends, "").trim(';') + ";UNTIL=" + if (allDay) last.take(8) else last
        }
    }
}

/** Entende "toda terça", "todo dia 10", "a cada 15 dias", "até junho" e tira esses trechos do texto. */
internal object RepeatParser {
    private val N = AppointmentParser.NUMBER
    private val MONTHS = AppointmentParser.MONTHS
    private val MONTH = "(?:${MONTHS.joinToString("|")})"
    private val DAY = "(?:${AppointmentParser.WEEKDAYS.joinToString("|")})"
    private const val EVERY = "tod[oa]s?(?: (?:as|os|a|o))?"
    private val one = "$DAY(?:s? feiras?|s)?"

    private val workdays = Regex("\\b(?:(?:$EVERY )?(?:de )?segunda(?: feira)? a(?:te)? sexta(?: feira)?|(?:(?:nos|em|$EVERY) )?dias? (?:de semana|uteis|util)|durante a semana)\\b")
    private val weekend = Regex("\\b(?:$EVERY|aos|nos) (?:fim|fins|final|finais) de semana\\b")
    private val placed = Regex("\\b(?:$EVERY |na |no |a |o )?(primeir|segund|terceir|quart|ultim)[oa] ($DAY)(?: feira)? (?:d[oe]|de cada|de todo|a cada) mes\\b")
    private val monthDay = Regex("\\b$EVERY dia ($N|primeiro)\\b(?! ?(?:h\\b|horas?|:|\\d))(?: (?:de (?:cada|todo) mes|do mes))?( de $MONTH\\b)?")
    private val otherDay = Regex("\\bdia sim(?: e)? dia nao\\b|\\bum dia sim(?: e)? (?:o )?outro nao\\b")
    private val otherWeek = Regex("\\bsemana sim(?: e)? semana nao\\b|\\bquinzenal(?:mente)?\\b|\\b$EVERY quinzena\\b")
    private val otherNamed = Regex("\\b(?:$EVERY |na |no )?($DAY)(?: feira)? sim(?: e)? $DAY(?: feira)? nao\\b")
    private val interval = Regex("\\b(?:a cada|cada|de $N em) ($N) (dias?|semanas?|mes(?:es)?|anos?)\\b")
    private val yearly = Regex("\\b(?:$EVERY anos?|(?:a )?cada ano|anualmente|uma vez (?:por|ao) ano)\\b")
    private val monthly = Regex("\\b(?:(?:de )?$EVERY mes(?:es)?|(?:de |a )?cada mes|mensal(?:mente)?|uma vez (?:por|ao) mes)\\b")
    private val weekly = Regex("\\b(?:$EVERY semanas?|(?:a )?cada semana|semanal(?:mente)?|uma vez (?:por|na) semana)\\b")
    private val daily = Regex("\\b(?:$EVERY dias?|diariamente|cada dia)\\b")
    private val eachPart = Regex("\\b$EVERY (manha|tarde|noite|madrugada)s?\\b")
    private val named = Regex(
        "\\b(?:(?:$EVERY|as|aos|nas|nos|na|no) )?$one(?:(?: e)? (?:(?:$EVERY|as|aos|a|ao|nas|nos|na|no) )?$one)*(?![a-z])",
    )
    private val sure = Regex("\\btod[oa]|\\b${DAY}s")
    private val name = Regex(DAY)

    private val times = Regex("\\b(?:por |durante |(?:n|pel)?as proximas )?($N) vezes\\b(?! (?:por|ao|na))")
    private val length = Regex("\\b(?:por|durante|(?:n|pel)?[ao]s proxim[ao]s) ($N) (dias?|semanas?|mes(?:es)?|anos?)\\b")
    private val until = Regex("\\bate (?:o |a )?(?=(?:fim|final|dia|mes|ano|$N de $MONTH|\\d{1,2}/|$MONTH)\\b|\\d{1,2}/)")
    private val yearEnd = Regex("^(?:(?:fim|final) d[eo] )?ano( que vem)?\\b")
    private val monthEnd = Regex("^(?:(?:fim|final) d[eo] )?mes( que vem)?\\b")
    private val inMonth = Regex("^(?:(?:fim|final) de )?($MONTH)(?: de (\\d{4}))?\\b")

    private val since = "\\b(?:a partir|comecando|iniciando|com inicio)"
    private val sinceMonth = Regex("$since (?:de |em )?($MONTH)(?: de (\\d{4}))?\\b")
    private val sinceWeek = Regex("$since (?:d?a |na )?(?:semana que vem|proxima semana)\\b")
    private val sinceDay = Regex("$since (?!das|as)(?=[a-z0-9])")
    private val once = Regex("\\b(?:(?:so|somente|apenas) (?:um|uma|ess[ea]|dess[ea]|est[ea]|dest[ea]|nest[ea]|ness[ea])(?: vez| dia)?|sem repetir|nao (?:e (?:pra|para) |precisa |quero que )?repet\\w+)\\b")

    fun take(text: AppointmentParser.Text, now: LocalDateTime): Repeat? {
        val repeat = kind(text) ?: return null
        text.take(times)?.let { (amount) -> return repeat.copy(times = number(amount).coerceAtLeast(1)) }
        text.take(length)?.let { (amount, unit) -> return repeat.copy(length = number(amount).coerceAtLeast(1) to unit(unit)) }
        return repeat.copy(until = until(text, now))
    }

    fun onlyOnce(text: AppointmentParser.Text) = text.take(once) != null

    /** O começo, em "a partir de janeiro". Verdadeiro se falou de começo; a data só vem quando é um mês ou a semana que vem. */
    fun start(text: AppointmentParser.Text, now: LocalDateTime): Pair<Boolean, LocalDate?> {
        text.take(sinceMonth)?.let { (month, year) -> return true to month(month, year, now).atDay(1) }
        if (text.take(sinceWeek) != null) return true to now.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        return (text.take(sinceDay) != null) to null
    }

    private fun kind(text: AppointmentParser.Text): Repeat? {
        if (text.take(workdays) != null) return Repeat(ChronoUnit.WEEKS, days = DayOfWeek.entries.take(5).toSet())
        if (text.take(weekend) != null) return Repeat(ChronoUnit.WEEKS, days = DayOfWeek.entries.drop(5).toSet())
        text.take(placed)?.let { (place, day) ->
            val week = listOf("primeir", "segund", "terceir", "quart").indexOf(place) + 1
            return Repeat(ChronoUnit.MONTHS, days = days(day), week = if (week == 0) -1 else week)
        }
        monthDay.find(text.folded)?.let { match ->
            val (day, month) = match.destructured
            text.change(monthDay) { "dia $day$month " }
            return Repeat(if (month.isEmpty()) ChronoUnit.MONTHS else ChronoUnit.YEARS)
        }
        if (text.take(otherDay) != null) return Repeat(ChronoUnit.DAYS, 2)
        text.take(otherNamed)?.let { (day) -> return Repeat(ChronoUnit.WEEKS, 2, days(day)) }
        if (text.take(otherWeek) != null) return Repeat(ChronoUnit.WEEKS, 2, named(text, false))
        text.take(interval)?.let { (amount, unit) ->
            val every = number(amount).coerceAtLeast(1)
            return when (unit(unit)) {
                // "A cada 15 dias" é a cada duas semanas, no mesmo dia da semana.
                ChronoUnit.DAYS -> when {
                    every == 15 -> Repeat(ChronoUnit.WEEKS, 2, named(text, false))
                    every == 30 -> Repeat(ChronoUnit.MONTHS)
                    every % 7 == 0 -> Repeat(ChronoUnit.WEEKS, every / 7, named(text, false))
                    else -> Repeat(ChronoUnit.DAYS, every)
                }
                ChronoUnit.WEEKS -> Repeat(ChronoUnit.WEEKS, every, named(text, false))
                else -> Repeat(unit(unit), every)
            }
        }
        if (text.take(yearly) != null) return Repeat(ChronoUnit.YEARS)
        if (text.take(monthly) != null) return Repeat(ChronoUnit.MONTHS)
        if (text.take(weekly) != null) return Repeat(ChronoUnit.WEEKS, days = named(text, false))
        named(text, true).let { if (it.isNotEmpty()) return Repeat(ChronoUnit.WEEKS, days = it) }
        if (text.take(daily) != null) return Repeat(ChronoUnit.DAYS)
        if (eachPart.containsMatchIn(text.folded)) {
            text.change(eachPart) { "da ${it.groupValues[1]} " }
            return Repeat(ChronoUnit.DAYS)
        }
        return null
    }

    /** Os dias da semana. Com [alone], só valem com "toda" ou no plural; "terça e quinta" pode ser só desta semana. */
    private fun named(text: AppointmentParser.Text, alone: Boolean): Set<DayOfWeek> {
        val match = named.findAll(text.folded).firstOrNull { sure.containsMatchIn(it.value) || !alone && days(it.value).size > 1 }
            ?: return emptySet()
        text.cut(match.range.first, match.range.last + 1)
        return days(match.value)
    }

    private fun days(said: String) = name.findAll(said).map { DayOfWeek.of(AppointmentParser.WEEKDAYS.indexOf(it.value) + 1) }.toSet()

    private fun until(text: AppointmentParser.Text, now: LocalDateTime): LocalDate? {
        val match = until.find(text.folded) ?: return null
        val rest = AppointmentParser.Text(text.original.substring(match.range.last + 1))
        val today = now.toLocalDate()
        val end = rest.take(yearEnd)?.let { (next) -> LocalDate.of(today.year + if (next.isEmpty()) 0 else 1, 12, 31) }
            ?: rest.take(monthEnd)?.let { (next) -> java.time.YearMonth.from(today).plusMonths(if (next.isEmpty()) 0 else 1).atEndOfMonth() }
            ?: rest.take(inMonth)?.let { (month, year) -> month(month, year, now).atEndOfMonth() }
            ?: AppointmentParser.date(rest, now)?.first ?: return null
        text.cut(match.range.first, with = rest.original)
        return end
    }

    private fun month(name: String, year: String, now: LocalDateTime): java.time.YearMonth {
        val this_ = java.time.YearMonth.from(now)
        val month = MONTHS.indexOf(name) + 1
        if (year.isNotEmpty()) return java.time.YearMonth.of(year.toInt(), month)
        return java.time.YearMonth.of(this_.year, month).let { if (it < this_) it.plusYears(1) else it }
    }

    private fun number(said: String) = AppointmentParser.number(said) ?: 1

    private fun unit(said: String) = when (said[0]) {
        'd' -> ChronoUnit.DAYS
        's' -> ChronoUnit.WEEKS
        'm' -> ChronoUnit.MONTHS
        else -> ChronoUnit.YEARS
    }
}
