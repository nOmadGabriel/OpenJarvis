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
    )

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
    fun add(title: String, start: LocalDateTime, end: LocalDateTime): Boolean {
        val calendar = target() ?: return false
        val zone = ZoneId.systemDefault()
        val resolver = context.contentResolver
        val uri = resolver.insert(
            Events.CONTENT_URI,
            ContentValues().apply {
                put(Events.CALENDAR_ID, calendar.id)
                put(Events.TITLE, title)
                put(Events.DTSTART, start.atZone(zone).toInstant().toEpochMilli())
                put(Events.DTEND, end.atZone(zone).toInstant().toEpochMilli())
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
        return resolver.query(uri, arrayOf(Events.TITLE), null, null, null).rows { it.getString(0) } == listOf(title)
    }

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
            Instances.SELF_ATTENDEE_STATUS, Instances.STATUS,
        )
        return context.contentResolver.query(uri, columns, "${Instances.VISIBLE} = 1", null, null).rows {
            val refused = it.getInt(5) == Attendees.ATTENDEE_STATUS_DECLINED
            val canceled = !it.isNull(6) && it.getInt(6) == Instances.STATUS_CANCELED
            if (refused || canceled) return@rows null
            val allDay = it.getInt(4) == 1
            val own = if (allDay) ZoneOffset.UTC else zone
            fun local(column: Int) = Instant.ofEpochMilli(it.getLong(column)).atZone(own).toLocalDateTime()
            val title = it.getString(1)?.takeIf(String::isNotBlank) ?: "Sem título"
            Event(it.getLong(0), title, local(2), local(3), allDay)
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
