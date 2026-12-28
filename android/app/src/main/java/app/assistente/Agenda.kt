package app.assistente

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Lê e grava na agenda do Android, que o Google Agenda sincroniza com a conta. */
class Agenda(private val context: Context) {
    data class Target(val id: Long, val name: String, val account: String, val main: Boolean)

    data class Event(
        val id: Long, val title: String, val start: LocalDateTime, val end: LocalDateTime, val allDay: Boolean,
        /** Início como está gravado, que identifica o dia dentro de uma repetição. */
        val begin: Long = 0,
        val repeats: Boolean = false,
        /** Se é um dia já alterado de uma repetição, o compromisso que se repete. */
        val original: Long? = null,
        /** Falso se outra pessoa criou ou se a agenda é só de leitura. */
        val mine: Boolean = true,
    ) {
        val series get() = original ?: id
    }

    fun hasAccess() = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Agendas em que dá para marcar, com a principal do Google primeiro. */
    fun targets(): List<Target> {
        if (!hasAccess()) return emptyList()
        val columns = arrayOf(
            Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE,
            Calendars.IS_PRIMARY, Calendars.SYNC_EVENTS,
        )
        val filter = "${Calendars.CALENDAR_ACCESS_LEVEL} >= ${Calendars.CAL_ACCESS_CONTRIBUTOR}"
        return context.contentResolver.query(Calendars.CONTENT_URI, columns, filter, null, null).rows {
            val google = it.getString(3) == "com.google"
            val main = google && it.getInt(4) == 1
            val order = (if (it.getInt(5) == 1) 0 else 4) + (if (main) 0 else if (google) 1 else 2)
            order to Target(it.getLong(0), it.getString(1).orEmpty(), it.getString(2).orEmpty(), main)
        }.sortedBy { it.first }.map { it.second }
    }

    /** A agenda escolhida em Ajustes ou, sem escolha válida, a principal. */
    fun target(): Target? = targets().let { all -> all.firstOrNull { it.id == Prefs(context).calendarId } ?: all.firstOrNull() }

    /** Grava com aviso 1 hora antes e devolve verdadeiro só se o compromisso pôde ser lido de volta. */
    fun add(title: String, start: LocalDateTime, end: LocalDateTime, repeat: Repeat? = null): Boolean {
        val calendar = target() ?: return false
        val zone = ZoneId.systemDefault()
        val resolver = context.contentResolver
        val uri = resolver.insert(
            Events.CONTENT_URI,
            ContentValues().apply {
                put(Events.CALENDAR_ID, calendar.id)
                put(Events.TITLE, title)
                put(Events.DTSTART, start.atZone(zone).toInstant().toEpochMilli())
                // Quem se repete leva a duração no lugar do fim.
                if (repeat == null) {
                    put(Events.DTEND, millis(end))
                } else {
                    put(Events.DURATION, "P${java.time.Duration.between(start, end).seconds}S")
                    put(Events.RRULE, repeat.rule(start.toLocalDate(), zone))
                }
                put(Events.EVENT_TIMEZONE, zone.id)
            },
        ) ?: return false
        val id = ContentUris.parseId(uri)
        resolver.insert(
            Reminders.CONTENT_URI,
            ContentValues().apply {
                put(Reminders.EVENT_ID, id)
                put(Reminders.MINUTES, REMINDER_MINUTES)
                put(Reminders.METHOD, Reminders.METHOD_ALERT)
            },
        )
        if (repeat != null) return between(start, end).any { it.id == id && it.start == start && it.end == end && it.repeats }
        return resolver.query(uri, arrayOf(Events.TITLE), null, null, null).rows { it.getString(0) } == listOf(title)
    }

    /** Muda o horário e confere na agenda. De um compromisso que se repete, muda só o dia pedido. */
    fun move(event: Event, start: LocalDateTime, end: LocalDateTime): Boolean {
        val from = millis(start)
        val to = millis(end)
        if (event.repeats) {
            except(event) {
                put(Events.DTSTART, from)
                put(Events.DURATION, "P${(to - from) / 1000}S")
                put(Events.STATUS, Events.STATUS_CONFIRMED)
            }
        } else {
            val times = ContentValues().apply {
                put(Events.DTSTART, from)
                put(Events.DTEND, to)
            }
            context.contentResolver.update(uri(event), times, null, null)
        }
        return between(start, end).any { it.series == event.series && it.start == start && it.end == end } && !stands(event)
    }

    /** Tira da agenda e confere. De um compromisso que se repete, tira só o dia pedido. */
    fun remove(event: Event): Boolean {
        val canceled = ContentValues().apply { put(Events.STATUS, Events.STATUS_CANCELED) }
        when {
            event.repeats -> except(event) { putAll(canceled) }
            // Apagar um dia alterado traria de volta o dia original da repetição.
            event.original != null -> context.contentResolver.update(uri(event), canceled, null, null)
            else -> context.contentResolver.delete(uri(event), null, null)
        }
        return !stands(event)
    }

    /** Tira este e todos os seguintes de uma repetição, e mantém os que já passaram. */
    fun removeFrom(event: Event): Boolean {
        val resolver = context.contentResolver
        val (rule, first) = resolver.query(uri(event), arrayOf(Events.RRULE, Events.DTSTART), null, null, null)
            .rows { it.getString(0) to it.getLong(1) }.singleOrNull() ?: return false
        if (rule.isNullOrEmpty()) return false
        // Os dias que já foram mudados são gravados à parte e não acompanham a regra.
        val changed = resolver.query(
            Events.CONTENT_URI, arrayOf(Events._ID),
            "${Events.ORIGINAL_ID} = ? AND ${Events.ORIGINAL_INSTANCE_TIME} >= ?", arrayOf("${event.id}", "${event.begin}"), null,
        ).rows { it.getLong(0) }
        for (id in changed) {
            val canceled = ContentValues().apply { put(Events.STATUS, Events.STATUS_CANCELED) }
            resolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, id), canceled, null, null)
        }
        if (event.begin <= first) {
            resolver.delete(uri(event), null, null)
        } else {
            val shorter = ContentValues().apply { put(Events.RRULE, Repeat.stop(rule, event.begin, event.allDay)) }
            resolver.update(uri(event), shorter, null, null)
        }
        return between(event.start, event.start.plusYears(1)).none { it.series == event.id && it.begin >= event.begin }
    }

    fun hasGuests(event: Event): Boolean {
        val columns = arrayOf(Attendees.ATTENDEE_EMAIL)
        return context.contentResolver.query(Attendees.CONTENT_URI, columns, "${Attendees.EVENT_ID} = ?", arrayOf("${event.id}"), null)
            .rows { it.getString(0) }.size > 1
    }

    private fun except(event: Event, values: ContentValues.() -> Unit) {
        context.contentResolver.insert(
            ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, event.id),
            ContentValues().apply {
                put(Events.ORIGINAL_INSTANCE_TIME, event.begin)
                values()
            },
        )
    }

    /** O compromisso ainda está no horário antigo. */
    private fun stands(event: Event) =
        between(event.start, maxOf(event.end, event.start.plusMinutes(1))).any { it.series == event.series && it.start == event.start }

    private fun uri(event: Event) = ContentUris.withAppendedId(Events.CONTENT_URI, event.id)

    private fun millis(time: LocalDateTime) = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun day(date: LocalDate): List<Event> = between(date.atStartOfDay(), date.plusDays(1).atStartOfDay())

    /** Compromissos que tocam o intervalo, em ordem. Deixa de fora os recusados e os de agendas ocultas. */
    fun between(from: LocalDateTime, to: LocalDateTime): List<Event> {
        if (!hasAccess()) return emptyList()
        val zone = ZoneId.systemDefault()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            // Um dia de folga: o horário dos eventos de dia inteiro é gravado em UTC.
            ContentUris.appendId(it, from.minusDays(1).atZone(zone).toInstant().toEpochMilli())
            ContentUris.appendId(it, to.plusDays(1).atZone(zone).toInstant().toEpochMilli())
        }.build()
        val columns = arrayOf(
            Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY,
            Instances.SELF_ATTENDEE_STATUS, Instances.STATUS, Instances.RRULE, Instances.ORIGINAL_ID,
            Instances.IS_ORGANIZER, Instances.CALENDAR_ACCESS_LEVEL,
        )
        return context.contentResolver.query(uri, columns, "${Instances.VISIBLE} = 1", null, null).rows {
            val refused = it.getInt(5) == Attendees.ATTENDEE_STATUS_DECLINED
            val canceled = !it.isNull(6) && it.getInt(6) == Instances.STATUS_CANCELED
            if (refused || canceled) return@rows null
            val allDay = it.getInt(4) == 1
            val own = if (allDay) ZoneOffset.UTC else zone
            fun local(column: Int) = Instant.ofEpochMilli(it.getLong(column)).atZone(own).toLocalDateTime()
            val title = it.getString(1)?.takeIf(String::isNotBlank) ?: "Sem título"
            val writable = it.isNull(10) || it.getInt(10) >= Calendars.CAL_ACCESS_CONTRIBUTOR
            Event(
                it.getLong(0), title, local(2), local(3), allDay, it.getLong(2), !it.getString(7).isNullOrEmpty(),
                if (it.isNull(8)) null else it.getLong(8), writable && (it.isNull(9) || it.getInt(9) == 1),
            )
        }.filterNotNull()
            .filter { it.start < to && (it.end > from || it.start == it.end && it.start >= from) }
            .sortedWith(compareBy({ !it.allDay }, { it.start }))
    }

    private fun <T> Cursor?.rows(read: (Cursor) -> T): List<T> = this?.use { cursor ->
        buildList { while (cursor.moveToNext()) add(read(cursor)) }
    } ?: emptyList()

    companion object {
        const val REMINDER_MINUTES = 60
        val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

        /** Lista falada de um dia, com um compromisso por linha. Para hoje, só o que ainda não terminou, a menos que [whole] peça o dia inteiro. */
        fun describe(events: List<Event>, date: LocalDate, now: LocalDateTime, whole: Boolean = false): String {
            val today = date == now.toLocalDate()
            val (left, past) = events.partition { it.allDay || it.end > now }
            val list = if (whole) events else left
            val day = if (today) "hoje" else Say.onDay(date, now.toLocalDate())
            if (list.isEmpty()) return "Você não tem ${if (past.isEmpty()) "" else "mais "}compromissos $day."
            val still = if (past.isNotEmpty() && !whole) "ainda " else ""
            val count = if (list.size == 1) "1 compromisso" else "${list.size} compromissos"
            val gone = when {
                !whole || past.isEmpty() -> ""
                past.size == list.size -> if (past.size == 1) ", que já passou" else ", e todos já passaram"
                past.size == 1 -> ", e 1 já passou"
                else -> ", e ${past.size} já passaram"
            }
            return "Você ${still}tem $count $day$gone.\n" + list.joinToString("\n") {
                val time = if (it.allDay || it.start.toLocalDate() < date) "o dia todo" else Say.at(it.start.toLocalTime())
                "${time.replaceFirstChar(Char::uppercase)}, ${it.title}."
            }
        }
    }
}
