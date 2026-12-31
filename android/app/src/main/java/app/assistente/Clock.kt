package app.assistente

import android.app.ActivityManager
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.provider.AlarmClock
import android.service.voice.VoiceInteractionService
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Pedidos ao relógio do celular. Horário ou duração nulos ainda precisam ser perguntados. */
sealed interface ClockOrder {
    data class Alarm(
        val time: LocalTime? = null,
        val days: Set<DayOfWeek> = emptySet(),
        val date: LocalDate? = null,
        val label: String? = null,
        /** "Me acorde às 3" é de madrugada; "alarme às 3", o próximo 3 que vier. */
        val waking: Boolean = false,
    ) : ClockOrder {
        /** Quando toca pela primeira vez. */
        fun first(now: LocalDateTime): LocalDateTime? {
            val at = time ?: return null
            return (0L..7L).map { now.toLocalDate().plusDays(it).atTime(at) }
                .first { it > now && (days.isEmpty() || it.dayOfWeek in days) }
        }
    }

    data class Timer(val seconds: Int? = null, val label: String? = null) : ClockOrder
    data object NextAlarm : ClockOrder

    /** Pode ser o alarme que está tocando ou um marcado; quem atende descobre. */
    data class StopAlarm(val time: LocalTime? = null) : ClockOrder
    data object StopTimer : ClockOrder

    /** Sem [old], vale o próximo que vai tocar. Com [loose], a pessoa não disse se é de manhã ou à noite. */
    data class ChangeAlarm(val old: LocalTime?, val new: Alarm, val loose: Boolean = false) : ClockOrder {
        /** "Mude o das 7 para as 8" é a mesma parte do dia: escolhe a hora mais perto de [from]. */
        fun near(from: LocalTime): Alarm {
            val time = new.time ?: return new
            fun gap(at: LocalTime) = Math.floorMod(at.toSecondOfDay() - from.toSecondOfDay(), DAY).let { minOf(it, DAY - it) }
            return if (loose && gap(time.plusHours(12)) < gap(time)) new.copy(time = time.plusHours(12), date = null) else new
        }

        private companion object { const val DAY = 86_400 }
    }
    data object Snooze : ClockOrder
}

/** Entende pedidos de alarme e timer em português. */
object ClockParser {
    private val UNITS = listOf("zero", "uma?", "dois|duas", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze",
        "doze", "treze", "quatorze|catorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove")
    private val TENS = listOf("vinte", "trinta", "quarenta", "cinquenta", "sessenta", "setenta", "oitenta", "noventa")
    private val N = "(?:\\d{1,3}|(?:${TENS.joinToString("|")})(?: e (?:${UNITS.subList(1, 10).joinToString("|")})\\b)?|" +
        "${UNITS.asReversed().joinToString("|")})"
    private const val ALARM = "(?:alarmes?|despertador(?:es)?)"
    private const val TIMER = "(?:timer|taimer|temporizador|cronometro|contagem regressiva)"
    private const val PLEASE = "^(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?"
    private const val VERB = "(?:(?:voce )?(?:pode |consegue |quero que (?:voce )?|quero |preciso (?:de |que voce )?)?(?:me )?" +
        "(?:(?:colo[cq]|bot|marc|marq|cri|program|adicion|ativ|defin|agend|configur|lig|ajust|inici|comec|faz|fac|poe|ponh|por\\b)\\w* )?" +
        "(?:ai |pra mim |para mim )?)"
    private val D = "(?:(meia hora|(?:uma )?hora e meia)|($N) ?(?:horas?\\b|h(?:\\b|(?=\\d)))(?: ?(?:e )?(?:(meia)|($N)(?: ?(?:min|minutos?))?)\\b)?" +
        "|($N) ?(?:min|minutos?)\\b(?: e (?:(meio)|($N) ?(?:s|seg|segundos?))\\b)?|($N) ?(?:s|seg|segundos?)\\b)"
    private const val DAYS = "(segunda|terca|quarta|quinta|sexta|sabado|domingo)"

    private val stop = Regex(
        "$PLEASE(?:(?:voce )?(?:pode |quero )?)?(?:cancel|desativ|apag|exclu|remov|tir|delet|desmarc|deslig|desligu|par|interromp|silenci)\\w* " +
            "(?:(?:o|a|os|esse|este|meu|proximo|de tocar) )*($ALARM|$TIMER)\\b",
    )
    private val change = Regex(
        "$PLEASE(?:(?:voce )?(?:pode |quero |queria |preciso )?)?(?:mud|alter|troc|troq|pass|adi[ae]|atras|edit|ajust|remarc|remarq|reagend)\\w* (?:(?:o|a|os|esse|este|meu|proximo|horario|hora|do|de) )*$ALARM\\b",
    )
    private val toNew = Regex("(?:^| )(?:para|pra|pro)(?= )")
    private val snooze = Regex("$PLEASE(?:(?:ativa |coloca |aperta |poe )?(?:a |na |em )?(?:modo )?soneca|(?:adi[ae]r?|posterg\\w+) (?:o |esse )?$ALARM)$")
    private val next = Regex(
        "$PLEASE(?:(?:qual|quais|quando)(?: e| sao| esta| estao| toca)? |(?:a |para |pra )?que horas? (?:e|esta|toca|vai tocar) " +
            "|(?:eu )?(?:tenho|tem) (?:algum |um )?|(?:me )?(?:mostr|list|diz|dig|ver)\\w* )(?:(?:o|os|meus?|proximos?) )*$ALARM" +
            "(?: (?:marcados?|ativos?|programados?|ligados?|para|pra|amanha|hoje|toca|vai tocar))*$" +
            "|$PLEASE(?:o )?(?:meu )?proximo $ALARM$" +
            "|$PLEASE(?:a )?que horas (?:eu )?(?:vou acordar|acordo|tenho que acordar)(?: amanha)?$",
    )
    private val alarm = Regex("$PLEASE$VERB?(?:(?:um|uma|o|a|outro|meu) )?(?:novo )?$ALARM\\b")
    private val wake = Regex("$PLEASE(?:voce )?(?:(?:pode |quero (?:que voce )?|preciso (?:que voce )?)?me (?:acord|despert)\\w*|(?:quero|preciso) (?:acordar|levantar))\\b")
    private val timer = Regex("$PLEASE$VERB?(?:(?:um|uma|o|a|outro) )?(?:novo )?$TIMER\\b")
    private val timerLast = Regex("$PLEASE$VERB$D (?:no|de|em) $TIMER\\b")
    private val count = Regex("$PLEASE(?:cont[ae]r?|cronometr[ae]r?|marc[ae]r?|marque) (?=$D$)")
    private val warn = Regex("$PLEASE(?:voce )?(?:pode |quero que (?:voce )?)?me (?:avis|cham)\\w* (?=(?:daqui a|em|dentro de) $D)")

    private val later = Regex("\\b(?:para |pra )?(?:daqui (?:a )?|em |dentro de )$D")
    private val length = Regex("\\b(?:de |por |para |pra )?$D")
    private val part = Regex("\\b(?:da|de|a|pela) (manha|tarde|noite|madrugada)\\b")
    private const val TO = "(?:(?:para|pra|tocar|as|a|das|pelas|pras) )*"
    private val middle = Regex("\\b$TO(?:o |ao )?(meio dia|meia noite)(?: e (?:(meia)|($N)))?\\b")
    private val quarterTo = Regex("\\b(?:(?:para|pra) )?(?:as )?($N)(?: minutos)? (?:para|pra) (?:as?|o) ($N|meio dia|meia noite)\\b")
    private const val AFTER_HOUR = "(?: ?: ?(\\d{2})| ?h(?:oras?)?\\b(?: ?(?:e )?(%N%|meia)\\b(?: minutos?)?)?| ?h(\\d{2})| e (%N%|meia)\\b(?: minutos?)?)"
    private val after = AFTER_HOUR.replace("%N%", N)
    private val times = listOf(
        Regex("\\b(?:(?:para|pra|tocar) )*(?:as?|das|pelas|pras) ($N)$after?(?![\\d:])"),
        Regex("\\b$TO($N)$after(?![\\d:])"),
        Regex("\\b$TO(\\d{1,2})()()()()(?![\\d:])"),
    )
    private val bare = Regex("^$TO($N)$after?$")

    private val daily = Regex("\\b(?:tod[oa]s? (?:os |santo )?dias?(?! (?:de semana|uteis|util))|diariamente)\\b")
    private val eachPart = Regex("\\btod[ao]s?(?: as| os)? (manha|tarde|noite)s?\\b")
    private val workdays = Regex("\\b(?:(?:de )?segunda(?: feira)? (?:a|ate) sexta(?: feira)?|(?:(?:nos|em|todos os|todo) )?dias? (?:de semana|uteis|util)|durante a semana)\\b")
    private val weekend = Regex("\\b(?:(?:nos|no|todo|todos os|aos) )?(?:fim|fins|final|finais) de semana\\b")
    private val weekly = Regex("\\b(?:(?:tod[oa]s?|aos|nas|as)(?: [oa]s?)? $DAYS(?: feira)?s?|${DAYS}s|$DAYS(?: feira)?(?= (?:e )?(?:(?:no|na|as?) )?$DAYS))(?:(?: e|) (?:(?:tod[oa]s?|aos?|as?|no|na) )?$DAYS(?: feira)?s?)*\\b")
    private val name = Regex(DAYS)
    private val noise = Regex("^(?:(?:com o nome(?: de)?|chamado|para(?: eu)?|pra(?: eu)?|de|do|da|que|e|o|a|um|uma|mim|ai|tocar|por favor|me|no|na|em) )+|(?: (?:para|pra|de|do|da|que|e|o|a|as|no|na|em|tocar|jarvis|por favor|mim))+$")

    fun parse(spoken: String, now: LocalDateTime): ClockOrder? {
        val text = AppointmentParser.Text(spoken)
        if (snooze.containsMatchIn(text.folded)) return ClockOrder.Snooze
        if (next.containsMatchIn(text.folded)) return ClockOrder.NextAlarm
        if (text.find(change) != null) {
            text.take(change)
            // "Das 7 para as 8": o horário novo vem depois do "para".
            val at = toNew.find(text.folded)?.range
            val before = AppointmentParser.Text(if (at == null) "" else text.original.substring(0, at.first))
            val after = if (at == null) text.original else text.original.substring(at.last + 1)
            return ClockOrder.ChangeAlarm(
                alarm(before, now, false, answer = true).time, alarm(AppointmentParser.Text(after), now, false, answer = true), loose(after, now),
            )
        }
        text.take(stop)?.let { (what) ->
            return if (Regex(ALARM).matches(what)) ClockOrder.StopAlarm(alarm(text, now, false).time) else ClockOrder.StopTimer
        }
        text.find(timerLast)?.let { return ClockOrder.Timer(seconds(it)) }
        if (text.take(timer) != null || text.take(count) != null || text.take(warn) != null) {
            return ClockOrder.Timer((text.take(later) ?: text.take(length))?.let(::seconds), label(text))
        }
        if (text.take(alarm) != null) return alarm(text, now, false).let { it.copy(label = label(text)) }
        if (text.take(wake) != null) return alarm(text, now, true)
        return null
    }

    /** "Às 8" muda conforme a hora em que se pergunta; "às 20" e "8 da noite", não. */
    fun loose(spoken: String, now: LocalDateTime): Boolean {
        val text = AppointmentParser.Text(spoken)
        if (text.find(later) != null || AppointmentParser.date(AppointmentParser.Text(spoken), now) != null) return false
        fun at(hour: Int) = alarm(AppointmentParser.Text(spoken), now.toLocalDate().atTime(hour, 0, 30), false, answer = true).time
        return listOf(0, 12).map(::at).distinct().size > 1
    }

    /** Só o horário e os dias, tirados de [text]: serve para outros pedidos com hora marcada. */
    internal fun moment(text: AppointmentParser.Text, now: LocalDateTime): ClockOrder.Alarm {
        text.change(eachPart) { "todo dia da ${it.groupValues[1]} " }
        return alarm(text, now, false)
    }

    /** Junta a resposta de "para que horas?" ou "de quanto tempo?". */
    fun complete(order: ClockOrder.Alarm, spoken: String, now: LocalDateTime): ClockOrder.Alarm {
        val found = alarm(AppointmentParser.Text(spoken), now, order.waking, order.date, answer = true)
        return found.copy(days = found.days.ifEmpty { order.days }, date = found.date ?: order.date, label = order.label)
    }

    fun complete(order: ClockOrder.Timer, spoken: String): ClockOrder.Timer {
        val text = AppointmentParser.Text(spoken)
        val said = text.take(length)?.let(::seconds) ?: number(text.folded)?.let { it * 60 }
        return order.copy(seconds = said?.takeIf { it in 1..MAX_SECONDS })
    }

    private fun alarm(
        text: AppointmentParser.Text, now: LocalDateTime, waking: Boolean, known: LocalDate? = null, answer: Boolean = false,
    ): ClockOrder.Alarm {
        text.take(later)?.let { found ->
            val at = seconds(found)?.let { now.plusSeconds(it.toLong()) } ?: return ClockOrder.Alarm(waking = waking)
            // O relógio só aceita minutos inteiros: arredonda para cima, para não tocar antes.
            val whole = if (at.second == 0 && at.nano == 0) at else at.withSecond(0).withNano(0).plusMinutes(1)
            return ClockOrder.Alarm(whole.toLocalTime(), date = whole.toLocalDate(), waking = waking)
        }
        val days = when {
            text.take(workdays) != null -> DayOfWeek.entries.take(5).toSet()
            text.take(weekend) != null -> DayOfWeek.entries.drop(5).toSet()
            text.take(daily) != null -> DayOfWeek.entries.toSet()
            else -> text.find(weekly)?.let { found ->
                text.take(weekly)
                name.findAll(found.first()).map { DayOfWeek.of(DAYS.trim('(', ')').split('|').indexOf(it.value) + 1) }.toSet()
            }.orEmpty()
        }
        val date = if (days.isEmpty()) AppointmentParser.date(text, now)?.first else null
        val period = text.take(part)?.first()
        val time = time(text, period, answer)
        return ClockOrder.Alarm(time?.let { (at, zero) -> guess(at, zero, period, date ?: known, now, waking) }, days, date, waking = waking)
    }

    /** O horário como foi dito e se ele já deixa claro que é no relógio de 24 horas. */
    private fun time(text: AppointmentParser.Text, period: String?, answer: Boolean): Pair<LocalTime, Boolean>? {
        text.take(quarterTo)?.let { (less, hour) ->
            val base = when (hour) {
                "meio dia" -> 12
                "meia noite" -> 0
                else -> number(hour)
            }
            val minutes = number(less)
            if (base != null && base < 24 && minutes in 1..59) return LocalTime.of(base, 0).minusMinutes(minutes!!.toLong()) to (hour.startsWith("mei"))
        }
        text.take(middle)?.let { (word, half, extra) ->
            val minutes = if (half.isNotEmpty()) 30 else if (extra.isEmpty()) 0 else number(extra)?.takeIf { it < 60 } ?: 0
            return LocalTime.of(if (word == "meio dia") 12 else 0, minutes) to true
        }
        val found = times.firstNotNullOfOrNull(text::take) ?: (if (answer) text.take(bare) else null) ?: return null
        val hour = number(found[0]) ?: return null
        val said = found.drop(1).firstOrNull { it.isNotEmpty() }
        val minute = if (said == null) 0 else if (said == "meia") 30 else number(said) ?: return null
        if (hour > 24 || minute > 59) return null
        return LocalTime.of(hour % 24, minute) to (found[0].startsWith("0") || hour == 24)
    }

    private fun guess(
        said: LocalTime, exact: Boolean, period: String?, date: LocalDate?, now: LocalDateTime, waking: Boolean,
    ): LocalTime {
        if (exact || said.hour > 12) return said
        val later = said.plusHours(12)
        return when (period) {
            "tarde" -> if (said.hour == 12) said else later
            "noite" -> later
            "madrugada" -> if (said.hour == 12) later else said
            "manha" -> said
            else -> {
                val today = date == null || date == now.toLocalDate()
                val passed = date == now.toLocalDate() && now.toLocalDate().atTime(said) <= now
                when {
                    passed && said.hour < 12 -> later
                    waking || said.hour !in 1..4 -> said
                    !today -> later
                    // De noite, "às 3" é o da madrugada que vem; de dia, o da tarde.
                    now.toLocalTime() < said || now.toLocalTime() >= later -> said
                    else -> later
                }
            }
        }
    }

    private fun seconds(found: List<String>): Int? {
        val at = found.size - 8
        val part = found.subList(at, found.size)
        fun n(i: Int) = number(part[i]) ?: 0
        val total = when {
            part[0] == "meia hora" -> 1800
            part[0].isNotEmpty() -> 5400
            part[1].isNotEmpty() -> n(1) * 3600 + if (part[2].isNotEmpty()) 1800 else n(3) * 60
            part[4].isNotEmpty() -> n(4) * 60 + if (part[5].isNotEmpty()) 30 else n(6)
            else -> n(7)
        }
        return total.takeIf { it in 1..MAX_SECONDS }
    }

    internal fun number(said: String): Int? {
        if (said.firstOrNull()?.isDigit() == true) return said.toIntOrNull()
        val words = said.split(" e ")
        val first = TENS.indexOf(words[0])
        val unit = UNITS.indexOfFirst { Regex(it).matches(words.last()) }
        return when {
            first < 0 -> unit.takeIf { it >= 0 && words.size == 1 }
            words.size == 1 -> (first + 2) * 10
            else -> unit.takeIf { it in 1..9 }?.let { (first + 2) * 10 + it }
        }
    }

    private fun label(text: AppointmentParser.Text): String? {
        text.trimTo(noise)
        return text.original.takeIf { it.length > 2 && it.any(Char::isLetter) }?.take(40)?.replaceFirstChar(Char::uppercase)
    }

    private const val MAX_SECONDS = 24 * 3600
}

/** Frases sobre alarmes e timers. */
object ClockTalk {
    private val NAMES = listOf("segunda", "terça", "quarta", "quinta", "sexta", "sábado", "domingo")

    fun repeats(days: Set<DayOfWeek>): String = when {
        days.size == 7 -> "todo dia"
        days == DayOfWeek.entries.take(5).toSet() -> "de segunda a sexta"
        days == DayOfWeek.entries.drop(5).toSet() -> "sábado e domingo"
        else -> days.sorted().map { NAMES[it.ordinal] }.let { if (it.size == 1) "toda semana, ${it[0]}" else it.dropLast(1).joinToString(", ") + " e " + it.last() }
    }

    fun moment(at: LocalDateTime, now: LocalDateTime): String {
        val day = when (at.toLocalDate()) {
            now.toLocalDate() -> "hoje"
            now.toLocalDate().plusDays(1) -> "amanhã"
            else -> Say.day(at.toLocalDate(), now.toLocalDate())
        }
        return "$day, ${Say.at(at.toLocalTime())}"
    }

    fun length(seconds: Int): String {
        fun part(value: Int, one: String) = if (value == 0) null else "$value $one${if (value == 1) "" else "s"}"
        return listOfNotNull(part(seconds / 3600, "hora"), part(seconds / 60 % 60, "minuto"), part(seconds % 60, "segundo")).joinToString(" e ")
    }
}

/** Fala com o app de relógio do celular pelos pedidos oficiais do Android. */
class ClockControl(private val context: Context) {
    /** Próximo alarme do celular, de qualquer app. */
    fun next(): LocalDateTime? = context.getSystemService(AlarmManager::class.java).nextAlarmClock
        ?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it.triggerTime), ZoneId.systemDefault()).withSecond(0).withNano(0) }

    fun ringing() = context.getSystemService(AudioManager::class.java).activePlaybackConfigurations
        .any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    fun set(alarm: ClockOrder.Alarm) = send(AlarmClock.ACTION_SET_ALARM) {
        putExtra(AlarmClock.EXTRA_HOUR, alarm.time!!.hour)
        putExtra(AlarmClock.EXTRA_MINUTES, alarm.time.minute)
        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        alarm.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        // O calendário do Java começa no domingo, com 1.
        if (alarm.days.isNotEmpty()) putExtra(AlarmClock.EXTRA_DAYS, ArrayList(alarm.days.sorted().map { it.value % 7 + 1 }))
    }

    fun set(timer: ClockOrder.Timer) = send(AlarmClock.ACTION_SET_TIMER) {
        putExtra(AlarmClock.EXTRA_LENGTH, timer.seconds!!)
        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        timer.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
    }

    /** Desliga só o que está tocando. */
    fun silence() = send(AlarmClock.ACTION_DISMISS_ALARM) {
        putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
    }

    fun silenceTimer() = send(AlarmClock.ACTION_DISMISS_TIMER) {}

    fun snooze() = send(AlarmClock.ACTION_SNOOZE_ALARM) {}

    fun dismiss(at: LocalDateTime) = send(AlarmClock.ACTION_DISMISS_ALARM) {
        putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
        putExtra(AlarmClock.EXTRA_HOUR, at.hour)
        putExtra(AlarmClock.EXTRA_MINUTES, at.minute)
        putExtra(AlarmClock.EXTRA_IS_PM, at.hour >= 12)
    }

    fun showAlarms() = send(AlarmClock.ACTION_SHOW_ALARMS) {}

    fun showTimers() = send(AlarmClock.ACTION_SHOW_TIMERS) {} || showAlarms()

    private fun send(action: String, extras: Intent.() -> Unit): Boolean {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply(extras)
        // Com dois relógios instalados o Android perguntaria qual usar; fica o que veio com o celular.
        val found = context.packageManager.queryIntentActivities(intent, 0)
        val chosen = found.firstOrNull { it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 } ?: found.firstOrNull()
        chosen?.activityInfo?.let { intent.component = ComponentName(it.packageName, it.name) }
        return runCatching { context.startActivity(intent) }.onFailure { Diary.problem("Relógio não atendeu", it) }.isSuccess
    }

    companion object {
        /** O Android ignora, sem avisar, quem tenta abrir outro app em segundo plano sem ser o assistente do celular. */
        fun canOpenApps(context: Context): Boolean {
            if (VoiceInteractionService.isActiveService(context, ComponentName(context, AssistantService::class.java))) return true
            val state = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
            return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }
    }
}
