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
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Hora marcada para ler as notas em voz alta. Sem [days], é uma vez só, em [date]. */
data class Recital(
    val id: Long,
    /** Qual nota; nulo quer dizer todas. */
    val note: Long?,
    val time: LocalTime,
    val days: Set<DayOfWeek>,
    val date: LocalDate?,
    /** Quando toca. Gravado para saber, depois de o celular ficar desligado, o que passou da hora. */
    val next: LocalDateTime,
) {
    fun title(notes: Notes) = if (note == null) "Todas as notas" else notes.get(note)?.name ?: "Nota apagada"

    fun repeats(): String = if (days.isEmpty()) ClockTalk.moment(next, LocalDateTime.now()) else "${ClockTalk.repeats(days)}, ${Say.at(time)}"

    companion object {
        /** A primeira vez depois de [now], ou nulo se já passou. */
        fun next(time: LocalTime, days: Set<DayOfWeek>, date: LocalDate?, now: LocalDateTime): LocalDateTime? =
            if (days.isEmpty() && date != null) date.atTime(time).takeIf { it > now } else ClockOrder.Alarm(time, days).first(now)
    }
}

/** Os horários marcados, guardados só no aparelho. */
class Recitals(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "leituras.tsv")) {
        Notes.migrate(context.filesDir)
    }

    fun all(): List<Recital> = synchronized(LOCK) {
        if (!file.exists()) return emptyList()
        file.readLines().mapNotNull { line ->
            runCatching {
                val p = line.split('\t')
                Recital(
                    p[0].toLong(), if (p[1] == ALL) null else p[1].toLong(), LocalTime.parse(p[2]),
                    p[3].map { DayOfWeek.of(it.digitToInt()) }.toSet(), p[4].takeIf { it.isNotEmpty() }?.let(LocalDate::parse), LocalDateTime.parse(p[5]),
                )
            }.getOrNull()
        }
    }

    fun of(note: Long?) = all().filter { it.note == note }

    /** Nulo se o horário já passou. Marcar de novo a mesma nota na mesma hora troca os dias. */
    fun add(note: Long?, time: LocalTime, days: Set<DayOfWeek>, date: LocalDate?, now: LocalDateTime): Recital? = synchronized(LOCK) {
        val next = Recital.next(time, days, date, now) ?: return null
        val old = all()
        val new = Recital((old.maxOfOrNull { it.id } ?: 0) + 1, note, time, days, if (days.isEmpty()) next.toLocalDate() else null, next)
        save(old.filterNot { it.note == note && it.time == time && (it.days.isEmpty() == days.isEmpty()) } + new)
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
                listOf(r.id, r.note ?: ALL, r.time, r.days.sorted().joinToString("") { "${it.value}" }, r.date ?: "", r.next).joinToString("\t") + "\n"
            },
        )
        check(draft.renameTo(file)) { "Horários não gravados" }
        version++
    }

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
        .onFailure { Diary.problem("Leitura marcada falhou", it) }.let {}

    companion object {
        private const val CHANNEL = "leituras"
        private const val LATE_MINUTES = 10L

        /** Lê o que deu a hora e agenda o próximo. */
        fun check(context: Context, now: LocalDateTime = LocalDateTime.now()) {
            val recitals = Recitals(context)
            val notes = Notes(context)
            // A leitura de uma nota apagada vai junto com ela.
            recitals.all().filter { it.note != null && notes.get(it.note) == null }.let { if (it.isNotEmpty()) recitals.remove(it) }
            val due = recitals.due(now)
            schedule(context, recitals.all())
            // Nota sem texto: não há o que ler, então fica quieto.
            val full = due.filter { r -> (if (r.note == null) notes.all() else listOfNotNull(notes.get(r.note))).any { it.lines.isNotEmpty() } }
            val (late, ready) = full.partition { it.next < now.minusMinutes(LATE_MINUTES) }
            late.forEach { notice(context, it, "O celular estava desligado ou ocupado.") }
            if (ready.isEmpty()) return
            val why = quiet(context)
            Diary.add("Hora de ler ${ready.size}: ${why ?: "pode falar"}")
            if (why != null) return ready.forEach { notice(context, it, why) }
            if (!VoiceService.recite(context, ready.map { it.note })) ready.forEach { notice(context, it, "O Android não deixou ler na hora.") }
        }

        /**
         * Por que não pode falar agora, ou nulo se pode. O silencioso sozinho não impede, mas alguns celulares ligam o Não perturbe junto com ele;
         * a pessoa escolhe se quer ouvir mesmo assim. No silêncio total, nem o alarme toca.
         */
        fun quiet(context: Context): String? {
            val filter = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
            val free = filter == NotificationManager.INTERRUPTION_FILTER_ALL || filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            return when {
                context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL -> "Você estava em uma ligação."
                free || filter != NotificationManager.INTERRUPTION_FILTER_NONE && Prefs(context).readInDisturb -> null
                else -> "O Não perturbe estava ligado."
            }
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

        private fun notice(context: Context, recital: Recital, why: String) = notice(context, recital.note, "Era para ${Say.at(recital.next.toLocalTime())}. $why")

        /** Avisa sem mostrar o conteúdo, que pode aparecer na tela bloqueada. */
        fun notice(context: Context, note: Long?, why: String) {
            Diary.add("Leitura não feita. $why")
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Leituras marcadas", NotificationManager.IMPORTANCE_DEFAULT))
            val id = id(note)
            val listen = PendingIntent.getForegroundService(
                context, id, VoiceService.reciting(context, listOf(note)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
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

        fun dismiss(context: Context, note: Long?) = context.getSystemService(NotificationManager::class.java).cancel(id(note))

        private fun id(note: Long?) = 100 + note.hashCode().and(0xffff)
    }
}
