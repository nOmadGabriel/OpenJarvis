package app.assistente

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.util.Log
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Hora marcada para ler as notas em voz alta. Sem [days], é uma vez só, em [date]. */
data class Recital(
    val id: Long,
    /** Nula quer dizer todas as notas; vazia, só as anotações soltas. */
    val list: String?,
    val time: LocalTime,
    val days: Set<DayOfWeek>,
    val date: LocalDate?,
    /** Quando toca. Gravado para saber, depois de o celular ficar desligado, o que passou da hora. */
    val next: LocalDateTime,
) {
    fun title() = if (list == null) "Todas as notas" else Notes.title(list)

    fun repeats(): String = if (days.isEmpty()) ClockTalk.moment(next, LocalDateTime.now()) else "${ClockTalk.repeats(days)}, ${Say.at(time)}"

    companion object {
        /** A primeira vez depois de [now], ou nulo se já passou. */
        fun next(time: LocalTime, days: Set<DayOfWeek>, date: LocalDate?, now: LocalDateTime): LocalDateTime? =
            if (days.isEmpty() && date != null) date.atTime(time).takeIf { it > now } else ClockOrder.Alarm(time, days).first(now)

        /** "suas notas", "a lista de compras". */
        fun what(list: String?) = when (list) {
            null -> "suas notas"
            "" -> "suas anotações"
            else -> "a lista $list"
        }
    }
}

/** Os horários marcados, guardados só no aparelho. */
class Recitals(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "leituras.tsv"))

    fun all(): List<Recital> = synchronized(LOCK) {
        if (!file.exists()) return emptyList()
        file.readLines().mapNotNull { line ->
            runCatching {
                val p = line.split('\t')
                Recital(
                    p[0].toLong(), if (p[1] == ALL) null else p[1], LocalTime.parse(p[2]),
                    p[3].map { DayOfWeek.of(it.digitToInt()) }.toSet(), p[4].takeIf { it.isNotEmpty() }?.let(LocalDate::parse), LocalDateTime.parse(p[5]),
                )
            }.getOrNull()
        }
    }

    fun of(list: String?) = all().filter { same(it.list, list) }

    /** Nulo se o horário já passou. Marcar de novo a mesma lista na mesma hora troca os dias. */
    fun add(list: String?, time: LocalTime, days: Set<DayOfWeek>, date: LocalDate?, now: LocalDateTime): Recital? = synchronized(LOCK) {
        val next = Recital.next(time, days, date, now) ?: return null
        val old = all()
        val new = Recital((old.maxOfOrNull { it.id } ?: 0) + 1, list, time, days, if (days.isEmpty()) next.toLocalDate() else null, next)
        save(old.filterNot { same(it.list, list) && it.time == time && (it.days.isEmpty() == days.isEmpty()) } + new)
        return new
    }

    fun remove(gone: List<Recital>): Unit = synchronized(LOCK) {
        val ids = gone.map { it.id }.toSet()
        save(all().filter { it.id !in ids })
    }

    /** Devolve o que já deu a hora e marca a próxima vez dos que se repetem; os de uma vez só saem. */
    fun due(now: LocalDateTime): List<Recital> = synchronized(LOCK) {
        val all = all()
        val due = all.filter { it.next <= now }
        // Recalcula todos: a pessoa pode ter viajado ou acertado o relógio.
        val left = all.mapNotNull { one -> Recital.next(one.time, one.days, one.date, now)?.let { one.copy(next = it) } }
        if (left != all) save(left)
        return due
    }

    private fun save(items: List<Recital>) {
        val draft = File(file.path + ".novo")
        draft.writeText(
            items.joinToString("") { r ->
                listOf(r.id, r.list ?: ALL, r.time, r.days.sorted().joinToString("") { "${it.value}" }, r.date ?: "", r.next).joinToString("\t") + "\n"
            },
        )
        check(draft.renameTo(file)) { "Horários não gravados" }
        version++
    }

    private fun same(one: String?, other: String?) = if (one == null || other == null) one == other else Notes.same(one, other)

    companion object {
        private val LOCK = Any()
        private const val ALL = "*"

        @Volatile
        var version = 0
            private set
    }
}

/** Acorda o app na hora marcada, também depois de reiniciar o celular ou mudar o relógio. */
class RecitalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = runCatching { check(context) }
        .onFailure { Log.e(TAG, "Leitura marcada falhou", it) }.let {}

    companion object {
        private const val TAG = "Assistente"
        private const val CHANNEL = "leituras"
        private const val LATE_MINUTES = 10L

        /** Lê o que deu a hora e agenda o próximo. */
        fun check(context: Context, now: LocalDateTime = LocalDateTime.now()) {
            val recitals = Recitals(context)
            val due = recitals.due(now)
            schedule(context, recitals.all())
            val notes = Notes(context)
            // Lista vazia: não há o que ler, então fica quieto.
            val full = due.filter { r -> if (r.list == null) notes.all().isNotEmpty() else notes.list(r.list).isNotEmpty() }
            val (late, ready) = full.partition { it.next < now.minusMinutes(LATE_MINUTES) }
            late.forEach { notice(context, it) }
            if (ready.isEmpty()) return
            if (quiet(context) || !VoiceService.recite(context, ready.map { it.list })) ready.forEach { notice(context, it) }
        }

        /** Em ligação ou no Não perturbe não fala. O silencioso sozinho não impede. */
        fun quiet(context: Context): Boolean {
            val filter = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
            val disturb = filter == NotificationManager.INTERRUPTION_FILTER_ALL || filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            return !disturb || context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL
        }

        @SuppressLint("MissingPermission") // USE_EXACT_ALARM vem com a instalação; no Android 12 pode ser negada.
        private fun schedule(context: Context, all: List<Recital>) {
            val manager = context.getSystemService(AlarmManager::class.java)
            val intent = PendingIntent.getBroadcast(
                context, 0, Intent(context, RecitalReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val next = all.minOfOrNull { it.next } ?: return manager.cancel(intent)
            val at = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        }

        fun notice(context: Context, recital: Recital) = notice(context, recital.list, "Era para ${Say.at(recital.next.toLocalTime())}.")

        /** Avisa sem mostrar o conteúdo, que pode aparecer na tela bloqueada. */
        fun notice(context: Context, list: String?, why: String) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Leituras marcadas", NotificationManager.IMPORTANCE_DEFAULT))
            val id = 100 + (list ?: "*").hashCode().and(0xffff)
            val listen = PendingIntent.getForegroundService(
                context, id, VoiceService.reciting(context, listOf(list)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val open = PendingIntent.getActivity(context, id, MainActivity.notesIntent(context), PendingIntent.FLAG_IMMUTABLE)
            manager.notify(
                id,
                Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle("Você tem notas para ouvir").setContentText("$why Toque em Ouvir quando puder.")
                    .setContentIntent(open).setAutoCancel(true)
                    .addAction(Notification.Action.Builder(null, "Ouvir", listen).setAuthenticationRequired(true).build())
                    .build(),
            )
        }

        fun dismiss(context: Context, list: String?) =
            context.getSystemService(NotificationManager::class.java).cancel(100 + (list ?: "*").hashCode().and(0xffff))
    }
}
