package app.assistente

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Para quando vai: uma data e hora, ou um tanto a mais ou a menos. */
data class NewTime(
    val date: LocalDate? = null, val time: LocalTime? = null, val minutes: Long? = null,
    val weekdayIsToday: Boolean = false, val shift: Long? = null,
)

/** Pedido de remarcar ou desmarcar. [title], [date] e [time] dizem qual compromisso é; [to], para quando vai. */
data class Change(
    val move: Boolean,
    val title: String? = null,
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val to: NewTime? = null,
    val next: Boolean = false,
    /** Pediu vários de uma vez, o que ele não faz. */
    val all: Boolean = false,
    /** Quer mexer na repetição inteira: "a terapia de toda terça", "para sempre". */
    val forever: Boolean = false,
) {
    val vague get() = title == null && date == null && time == null && !next
}

object ChangeParser {
    private val NUMBER = AppointmentParser.NUMBER
    private const val PLEASE = "^(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?(?:(?:voce )?(?:pode |consegue |quero que voce |quero |preciso |gostaria de )?)?(?:me )?"
    private const val END = "(?:a|e|o|ar|er|ir|ue|ia|ie|iar)?"
    private val drop = Regex("$PLEASE(?:(desmar[cq])|cancel|apag|exclu|delet|remov|tir)[a-z]{0,3}(?: (?:ai|pra mim|para mim))?(?= |$)")
    private val move = Regex(
        "$PLEASE(?:(remar[cq]|reagend)[a-z]{0,3}|(adi)(?:a|e|ar)|(antecip)$END|(?:transf[ei]r|mud|troc|troqu|alter|pass|empurr)$END)" +
            "(?: (?:ai|pra mim|para mim))?(?= |$)",
    )
    private val item = Regex(
        "\\b(?:agenda|calendario|compromissos?|eventos?|reuniao|reunioes|consultas?|dentista|medic[oa]|exames?|sessao|sessoes|encontro|aula|horario)\\b",
    )
    /** Coisas que se cancelam ou mudam, mas não ficam na agenda. */
    private val other = Regex(
        "\\b(?:musicas?|faixa|som|playlist|spotify|volume|voz|nome|cor|visual|tema|historico|alarmes?|despertador|timer|temporizador|pesquisa|" +
            "assinatura|mensage(?:m|ns)|fotos?|app|aplicativo|tela|luz|contato|ligacao|chamada|download)\\b",
    )
    private val nothing = Regex("(?:(?:isso|tudo|ai|aqui|essa?|este|agora|ja|por favor|jarvis) ?)*")
    private val all = Regex("\\btod[oa]s?\\b(?: (?:os|as|o|a)\\b)?|\\btudo\\b")
    private val always = Regex("\\b(?:(?:para|pra) sempre|de vez|definitivamente|(?:daqui |de agora )?(?:para|pra|por) (?:a )?(?:frente|diante)|(?:daqui )?em diante)\\b")
    private val eachDay = Regex("\\btod[oa]s? (?:(?:as|os) )?(?=(?:${AppointmentParser.WEEKDAYS.joinToString("|")})\\b)|\\b(?:de |d[oa]s )?(?:toda semana|todas as semanas|todo mes|todo dia|todos os dias)(?! \\d)\\b")
    private val next = Regex("\\b(?:(?:o|a) )?(?:meu |minha )?proxim[oa] (?=compromisso|evento)")
    private val inAgenda = Regex("\\b(?:da|na|do|no|em) (?:minha |meu )?(?:agenda|calendario)\\b")
    private val until = Regex("\\b(?:para|pra|pro|pras|pros)\\b")
    private val whenever = Regex("\\b(?:para|pra) (?:depois|mais tarde|mais cedo|(?:um )?outro (?:dia|horario)|(?:uma )?outra (?:hora|data))$")
    private val nextWeek = Regex("\\b(?:(?:a )?(?:semana que vem|proxima semana)|(?:a )?outra semana)\\b")
    private val shift = Regex(
        "(?:\\b(?:para|pra) )?(?:\\b(?:em|por|mais) )?\\b(?:(meia) hora|($NUMBER) (minutos?|horas?|dias?|semanas?)( e meia)?)" +
            "(?: (?:(mais tarde|depois|(?:para|pra) (?:a )?frente)|(mais cedo|antes)))?\\b",
    )
    private val beforeShift = Regex("\\b(?:para|pra|as|a|dia|de|das|daqui a)(?: a)? ?$")
    private val from = Regex("\\bd(as?) (?=$NUMBER\\b)")
    private val generic = Regex("^(?:compromissos?|eventos?|horario)(?: (?:chamado|marcado))?(?= |$)")
    private val edges = Regex(
        "^(?:(?:o|a|os|as|um|uma|meu|minha|meus|minhas|esse|essa|este|esta|de|do|da|das|para|pra|que|com) )+" +
            "|(?: (?:o|a|os|as|de|do|da|das|dos|no|na|em|e|para|pra|por favor|jarvis))+$" +
            "|^(?:o|a|os|as|de|do|da|das|em|no|na|meu|minha|por favor)$",
    )
    private val having = Regex("\\b(?:o )?que (?:eu )?(?:tenho|tem|esta|ta|estava)(?: marcad[oa])?\\b")

    fun parse(spoken: String, now: LocalDateTime): Change? {
        val text = AppointmentParser.Text(spoken)
        val verb: List<String>
        val moving: Boolean
        val dropped = text.take(drop)
        if (dropped != null) {
            verb = dropped
            moving = false
        } else {
            verb = text.take(move) ?: return null
            moving = true
        }
        if (nothing.matches(text.folded) && verb[0].isEmpty()) return null
        if (other.containsMatchIn(text.folded)) return null
        val known = verb[0].isNotEmpty() || item.containsMatchIn(text.folded)
        var forever = text.take(always) != null
        while (text.take(eachDay) != null) forever = true
        val every = text.take(all) != null
        val coming = text.take(next) != null
        text.take(inAgenda)
        val to = if (moving) target(text, now, verb[1].isNotEmpty(), verb[2].isNotEmpty()) else null
        val order = describe(text, now).copy(move = moving, to = to, next = coming, all = every).let {
            it.copy(forever = forever || every && it.title != null && it.date == null && it.time == null)
        }
        // "Mude", "passe", "apague" e parecidos servem para muita coisa: só valem com sinal de que é a agenda.
        val sure = known || coming || order.date != null || order.time != null || to != null ||
            verb.getOrElse(1) { "" }.isNotEmpty() || !moving && dropped != null && Regex("\\bcancel").containsMatchIn(AppointmentParser.fold(spoken))
        return order.takeIf { sure }
    }

    /** Qual compromisso a pessoa descreve: "o dentista de quinta", "das 15h", "a reunião com a Ana". */
    fun describe(spoken: String, now: LocalDateTime) = describe(AppointmentParser.Text(spoken), now)

    private fun describe(text: AppointmentParser.Text, now: LocalDateTime): Change {
        text.change(from) { "a" + it.groupValues[1].drop(1) + " " }
        val found = AppointmentParser.details(text, now, answer = false)
        text.take(having)
        text.trimTo(edges)
        text.trimTo(generic)
        text.trimTo(edges)
        return Change(false, text.original.trim().ifEmpty { null }, found.date, found.time)
    }

    /** A resposta a "para quando?" ou uma correção. Nulo se não falou de dia nem de hora. */
    fun target(spoken: String, now: LocalDateTime): NewTime? {
        val text = AppointmentParser.Text(spoken)
        return moved(text, false, false) ?: details(text, now, answer = true)
    }

    private fun target(text: AppointmentParser.Text, now: LocalDateTime, later: Boolean, sooner: Boolean): NewTime? {
        if (text.take(whenever) != null) return null
        moved(text, later, sooner)?.let { return it }
        // O último "para" que só tem data e hora depois dele: "jantar para dois para sexta às 20h".
        for (match in until.findAll(text.folded)) {
            val rest = AppointmentParser.Text(text.original.substring(match.range.last + 1))
            val found = details(rest, now, answer = false) ?: continue
            rest.trimTo(edges)
            if (rest.original.isNotBlank()) continue
            text.cut(match.range.first)
            return found
        }
        return null
    }

    private fun details(text: AppointmentParser.Text, now: LocalDateTime, answer: Boolean): NewTime? {
        val found = AppointmentParser.details(text, now, answer)
        if (found.date == null && found.time == null) return null
        return NewTime(found.date, found.time, found.minutes.takeIf { it != Draft.DEFAULT_MINUTES }, found.weekdayIsToday)
    }

    private fun moved(text: AppointmentParser.Text, later: Boolean, sooner: Boolean): NewTime? {
        val week = nextWeek.find(text.folded)
        if (week != null && Regex("(?:para|pra) $").containsMatchIn(text.folded.substring(0, week.range.first))) {
            text.take(Regex("\\b(?:para|pra) ${nextWeek.pattern.removePrefix("\\b")}"))
            return NewTime(shift = 7 * DAY)
        }
        val match = shift.findAll(text.folded).firstOrNull {
            val (_, _, _, _, after, before) = it.destructured
            after.isNotEmpty() || before.isNotEmpty() || (later || sooner) && !Regex("^(?:para|pra) ").containsMatchIn(it.value) &&
                !beforeShift.containsMatchIn(text.folded.substring(0, it.range.first))
        } ?: return null
        val (half, amount, unit, andHalf, after, before) = match.destructured
        val one = when {
            half.isNotEmpty() || unit.startsWith("hora") -> 60L
            unit.startsWith("minuto") -> 1L
            unit.startsWith("dia") -> DAY
            else -> 7 * DAY
        }
        val size = if (half.isNotEmpty()) 30 else AppointmentParser.number(amount)!! * one + if (andHalf.isNotEmpty()) one / 2 else 0
        text.cut(match.range.first, match.range.last + 1)
        return NewTime(shift = if (before.isNotEmpty() || sooner && after.isEmpty()) -size else size)
    }

    private const val DAY = 24 * 60L
}

/** Conversa para remarcar ou desmarcar. Só chega a [Turn.Drop] ou [Turn.Move] depois de um "sim" claro. */
class ChangeDialog(
    private var order: Change,
    /** Compromissos que tocam o intervalo, em ordem. */
    private val events: (LocalDateTime, LocalDateTime) -> List<Agenda.Event>,
    private val guests: (Agenda.Event) -> Boolean = { false },
) {
    sealed interface Turn {
        val text: String

        data class Ask(override val text: String) : Turn
        data class Stop(override val text: String) : Turn
        data class Drop(override val text: String, val event: Agenda.Event) : Turn
        /** Este e todos os seguintes de uma repetição. */
        data class DropAll(override val text: String, val event: Agenda.Event) : Turn
        data class Move(override val text: String, val event: Agenda.Event, val start: LocalDateTime, val end: LocalDateTime) : Turn
    }

    private enum class Step { WHICH, WHEN, SCOPE, CONFIRM, CONFIRM_ALL }

    private var step = Step.WHICH
    private var options = emptyList<Agenda.Event>()
    private var event: Agenda.Event? = null
    private var question = ""
    private var misses = 0
    private val kept = if (order.move) "Tudo bem, não remarquei." else "Tudo bem, não desmarquei."

    fun open(now: LocalDateTime): Turn {
        if (order.all && order.title == null && order.date == null) return ask(Step.WHICH, "Eu mudo um compromisso por vez. Qual deles?")
        if (order.vague) return ask(Step.WHICH, "Qual compromisso?")
        return look(now)
    }

    fun answer(text: String?, now: LocalDateTime): Turn {
        if (text == null) return missed()
        return when (step) {
            Step.WHICH -> which(text, now)
            Step.WHEN -> {
                val to = ChangeParser.target(text, now)
                if (to != null) {
                    order = order.copy(to = merge(to))
                    chosen(event!!, now)
                } else if (gaveUp(text)) {
                    Turn.Stop(kept)
                } else {
                    missed()
                }
            }
            Step.SCOPE -> scope(text, now)
            Step.CONFIRM -> confirm(text, now)
            Step.CONFIRM_ALL -> when (said(text)) {
                true -> Turn.DropAll("Pronto, desmarquei todos.", event!!)
                false -> Turn.Stop(kept)
                null -> missed()
            }
        }
    }

    private fun which(text: String, now: LocalDateTime): Turn {
        if (options.isNotEmpty()) position(text)?.let { return chosen(it, now) }
        if (gaveUp(text)) return Turn.Stop(kept)
        // "Remarque o dentista" também vale como resposta a "qual compromisso?".
        val said = ChangeParser.parse(text, now)?.takeIf { it.move == order.move && !it.vague }
            ?: ChangeParser.describe(text, now).copy(to = order.to)
        if (said.vague) return missed()
        if (options.isEmpty()) {
            order = said.copy(move = order.move, to = said.to ?: order.to)
            return look(now)
        }
        val left = options.filter { fits(it, said) }.let { some -> best(some, said.title) }
        return if (left.isEmpty()) missed() else found(left, now)
    }

    private fun look(now: LocalDateTime): Turn {
        // Quem encerra a repetição quer tirar os próximos, não o que já passou hoje.
        val from = order.date?.atStartOfDay()?.let { if (order.forever) maxOf(it, now) else it } ?: now
        val until = order.date?.plusDays(1)?.atStartOfDay() ?: now.plusDays(DAYS)
        val near = events(from, until).filter { fits(it, order.copy(title = null)) }
        if (order.next) {
            val first = near.firstOrNull { !it.allDay && it.start > now } ?: return Turn.Stop("Nada marcado nos próximos 6 meses.")
            return chosen(first, now)
        }
        val match = best(near, order.title)
        if (match.isNotEmpty()) return found(match, now)
        val name = order.title ?: "nenhum compromisso"
        val day = order.date?.let { " " + if (it == now.toLocalDate()) "hoje" else Say.onDay(it, now.toLocalDate()) }.orEmpty()
        val hour = order.time?.let { " " + Say.at(it) }.orEmpty()
        val sorry = "Não encontrei $name$day$hour."
        if (order.title != null && (order.date != null || order.time != null)) {
            val others = best(events(now, now.plusDays(DAYS)), order.title)
            if (others.isNotEmpty()) {
                // "Remarque o dentista na sexta às 16h", sem "para": o que não bate com a agenda é o horário novo.
                if (order.move && order.to == null) {
                    order = order.copy(date = null, time = null, to = NewTime(order.date, order.time))
                    return found(others, now)
                }
                return found(others, now, "$sorry ")
            }
        }
        if (order.date != null && order.title != null && near.isNotEmpty()) return found(near, now, "$sorry ", choose = true)
        return Turn.Stop(if (order.date == null) sorry.dropLast(1) + " nos próximos 6 meses." else sorry)
    }

    private fun found(match: List<Agenda.Event>, now: LocalDateTime, before: String = "", choose: Boolean = false): Turn {
        // De um compromisso que se repete, só interessa a próxima vez.
        val times = match.groupBy { it.series }.values
        options = times.map { same -> same.firstOrNull { order.forever && it.repeats } ?: same.first() }
        val one = options.singleOrNull()
        if (one != null && !choose) return chosen(one, now, before)
        val list = options.take(SPOKEN).joinToString("; ") { label(it, now) }
        val more = if (options.size > SPOKEN) "; e mais ${options.size - SPOKEN}" else ""
        val alone = if (order.all) "Eu mudo um por vez. " else ""
        return ask(Step.WHICH, "$before${alone}Você tem: $list$more. Qual deles?")
    }

    private fun chosen(picked: Agenda.Event, now: LocalDateTime, before: String = ""): Turn {
        event = picked
        if (!picked.mine) {
            return Turn.Stop("${picked.title} foi criado por outra pessoa ou está em uma agenda só de leitura. Mude pelo Google Agenda.")
        }
        val notes = (if (picked.repeats) "Ele se repete, e eu mudo só o desse dia. " else "") +
            if (runCatching { guests(picked) }.getOrDefault(false)) "Tem convidados, e o Google pode avisá-los. " else ""
        if (!order.move && picked.repeats) {
            if (order.forever) return askAll(before, now)
            if (order.date == null) {
                val alert = if (runCatching { guests(picked) }.getOrDefault(false)) "Tem convidados, e o Google pode avisá-los. " else ""
                return ask(Step.SCOPE, "$before${label(picked, now)}. Ele se repete. ${alert}Desmarco só o desse dia ou todos daqui para a frente?")
            }
        }
        if (!order.move) return ask(Step.CONFIRM, "$before${label(picked, now)}. ${notes}Posso desmarcar?")
        if (picked.allDay) return Turn.Stop("${picked.title} dura o dia todo. Esse eu ainda não remarco. Mude pelo Google Agenda.")
        val start = start(picked, now) ?: return ask(Step.WHEN, "$before${label(picked, now)}. Para quando?")
        if (start <= now) return again("Esse horário já passou. Para quando?")
        val end = start.plusMinutes(length(picked))
        if (start == picked.start && end == picked.end) return again("${picked.title} já está nesse horário. Para quando?")
        val today = now.toLocalDate()
        val old = picked.start
        val change = if (start.toLocalDate() == old.toLocalDate()) {
            "${picked.title}, ${Say.day(old.toLocalDate(), today)}, ${of(old.toLocalTime())} para ${to(start.toLocalTime())}"
        } else {
            "${picked.title}, de ${Say.day(old.toLocalDate(), today)}, ${Say.at(old.toLocalTime())}, " +
                "para ${Say.day(start.toLocalDate(), today)}, ${Say.at(start.toLocalTime())}"
        }
        val until = if (order.to?.minutes == null) "" else ", até ${Say.time(end.toLocalTime())}"
        val busy = events(start, end).firstOrNull { !it.allDay && !(it.id == picked.id && it.start == picked.start) }?.title
        val ending = if (busy == null) "Posso remarcar?" else "Nesse horário você já tem $busy. Remarco mesmo assim?"
        return ask(Step.CONFIRM, "$before$change$until. $notes$ending")
    }

    private fun askAll(before: String, now: LocalDateTime): Turn {
        val picked = event!!
        val guests = if (runCatching { guests(picked) }.getOrDefault(false)) "Tem convidados, e o Google pode avisá-los. " else ""
        val day = Say.onDay(picked.start.toLocalDate(), now.toLocalDate())
        return ask(Step.CONFIRM_ALL, "$before${picked.title} se repete. ${guests}O próximo é $day. Posso desmarcar esse e todos os seguintes?")
    }

    /** Só este ou todos. Dizer "só esse" já é a confirmação; "todos" ainda passa por mais uma pergunta. */
    private fun scope(text: String, now: LocalDateTime): Turn {
        val folded = AppointmentParser.fold(text)
        val every = Regex("\\b(?:tod[oa]s?|tudo|sempre|frente|diante|seguintes)\\b").containsMatchIn(folded)
        val single = Regex("\\b(?:so|somente|apenas|ess[ea]|dess[ea]|est[ea]|dest[ea])\\b").containsMatchIn(folded)
        val keep = Regex("\\b(?:nenhum|nunca|nada|deix\\w+|esque\\w+|mant[eh]\\w*)\\b").containsMatchIn(folded)
        val no = Regex("\\bnao\\b").containsMatchIn(folded)
        val only = Regex("\\b(?:so|somente|apenas)\\b").containsMatchIn(folded)
        return when {
            keep -> Turn.Stop(kept)
            every == single -> if (!every && gaveUp(text)) Turn.Stop(kept) else missed()
            // "Não, só esse" escolhe um; "não desmarque esse" não escolhe nenhum.
            single && no && !only -> Turn.Stop(kept)
            single -> Turn.Drop("Pronto, desmarquei só esse.", event!!)
            no -> missed()
            else -> askAll("", now)
        }
    }

    private fun confirm(text: String, now: LocalDateTime): Turn {
        val picked = event!!
        if (order.move) {
            val to = ChangeParser.target(text, now)
            if (to != null) {
                val before = start(picked, now) to length(picked)
                order = order.copy(to = merge(to))
                if (start(picked, now) to length(picked) != before) return chosen(picked, now)
            }
        }
        return when (said(text)) {
            true -> if (order.move) {
                val start = start(picked, now)!!
                Turn.Move("Pronto, remarquei.", picked, start, start.plusMinutes(length(picked)))
            } else {
                Turn.Drop("Pronto, desmarquei.", picked)
            }
            false -> Turn.Stop(kept)
            null -> missed()
        }
    }

    /** "Cancela" sozinho pode ser desistir ou confirmar, então não vale como resposta ao desmarcar. */
    private fun said(text: String): Boolean? {
        val folded = AppointmentParser.fold(text)
        if (Regex("\\b(?:nao|nunca|deix\\w+|esque\\w+|nada|nem|negativo|pare|mant[eh]\\w*)\\b").containsMatchIn(folded)) return false
        if (order.move && Regex("\\bcancel\\w*\\b").containsMatchIn(folded)) return false
        val yes = "\\b(?:sim|pode|isso|confirm\\w*|ok|okay|claro|certo|perfeito|beleza|positivo|exato|exatamente|" +
            (if (order.move) "remar\\w+|marca|marque|mud[ae]" else "desmar\\w+|apag\\w+") + ")\\b"
        return if (Regex(yes).containsMatchIn(folded)) true else null
    }

    private fun gaveUp(text: String) = Regex("\\b(?:nao|nenhum|nenhuma|cancela|cancele|deix\\w+|esque\\w+|nada)\\b")
        .containsMatchIn(AppointmentParser.fold(text))

    private fun merge(to: NewTime): NewTime {
        val old = order.to?.takeIf { it.shift == null && to.shift == null } ?: return to
        return NewTime(
            to.date ?: old.date, to.time ?: old.time, to.minutes ?: old.minutes, if (to.date != null) to.weekdayIsToday else old.weekdayIsToday,
        )
    }

    private fun start(event: Agenda.Event, now: LocalDateTime): LocalDateTime? {
        val to = order.to ?: return null
        if (to.shift != null) return event.start.plusMinutes(to.shift)
        val start = (to.date ?: event.start.toLocalDate()).atTime(to.time ?: event.start.toLocalTime())
        return if (to.weekdayIsToday && start <= now) start.plusWeeks(1) else start
    }

    private fun length(event: Agenda.Event) = order.to?.minutes ?: java.time.Duration.between(event.start, event.end).toMinutes()

    private fun fits(event: Agenda.Event, said: Change): Boolean {
        val day = said.date == null || event.start.toLocalDate() == said.date ||
            event.allDay && event.start.toLocalDate() <= said.date && event.end.toLocalDate() > said.date
        val at = event.start.toLocalTime()
        // "Das 7" pode ser das 19.
        return day && (said.time == null || !event.allDay && (at == said.time || at == said.time.plusHours(12)))
    }

    /** Os que têm todas as palavras do nome ou, se nenhum tiver, os que têm a maior parte. */
    private fun best(among: List<Agenda.Event>, title: String?): List<Agenda.Event> {
        val asked = words(title ?: return among)
        if (asked.isEmpty()) return among
        val scored = among.map { event ->
            val has = words(event.title)
            event to asked.count { word -> has.any { same(it, word) } }
        }
        val top = scored.maxOfOrNull { it.second } ?: 0
        return if (top * 2 <= asked.size && top < asked.size) emptyList() else scored.filter { it.second == top }.map { it.first }
    }

    private fun words(text: String) = AppointmentParser.fold(text).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in SMALL }

    private fun same(a: String, b: String) = a == b || minOf(a.length, b.length) >= 4 && (a.removeSuffix("s") == b.removeSuffix("s"))

    private fun position(text: String): Agenda.Event? {
        val said = AppointmentParser.fold(text).replace(Regex("[^a-z0-9]+"), " ").trim()
        val word = Regex("(?:(?:e )?(?:o|a|esse|essa) )?(primeir|segund|terceir|quart|ultim)[oa](?: (?:opcao|compromisso|deles|por favor))?")
            .matchEntire(said)?.groupValues?.get(1) ?: return null
        // "A segunda" e "quarta" também são dias da semana.
        val day = mapOf("segund" to java.time.DayOfWeek.MONDAY, "quart" to java.time.DayOfWeek.WEDNESDAY)[word]
        if (!said.contains(Regex("${word}o"))) options.filter { it.start.dayOfWeek == day }.singleOrNull()?.let { return it }
        return if (word == "ultim") options.last() else options.getOrNull(listOf("primeir", "segund", "terceir", "quart").indexOf(word))
    }

    private fun label(event: Agenda.Event, now: LocalDateTime) = "${event.title}, ${Say.day(event.start.toLocalDate(), now.toLocalDate())}, " +
        if (event.allDay) "o dia todo" else Say.at(event.start.toLocalTime())

    private fun of(time: LocalTime) = (if (time.hour in 0..1) "da " else "das ") + Say.time(time)

    private fun to(time: LocalTime) = (if (time.hour in 0..1) "a " else "as ") + Say.time(time)

    private fun again(text: String): Turn {
        order = order.copy(to = null)
        return ask(Step.WHEN, text)
    }

    private fun ask(next: Step, text: String): Turn {
        step = next
        question = text
        misses = 0
        return Turn.Ask(text)
    }

    private fun missed(): Turn {
        misses++
        if (misses > 1) return Turn.Stop("Não entendi, então não mudei nada.")
        return Turn.Ask("Não entendi. $question")
    }

    companion object {
        const val DAYS = 180L
        private const val SPOKEN = 3
        private val SMALL = setOf("o", "a", "os", "as", "de", "do", "da", "dos", "das", "com", "no", "na", "em", "e", "um", "uma", "para", "pra",
            "meu", "minha", "compromisso", "evento")
    }
}
