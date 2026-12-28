package app.assistente

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

/** Escuta a palavra de ativação e conduz a conversa: ouvir, entender, agir e responder. */
class VoiceService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var music: MusicController
    private lateinit var spotify: SpotifySearch
    private lateinit var agenda: Agenda
    private lateinit var notes: Notes
    private lateinit var recitals: Recitals
    private lateinit var clock: ClockControl
    private lateinit var transcriber: Transcriber
    private lateinit var speaker: Speaker
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var focus: AudioFocusRequest
    private lateinit var loudFocus: AudioFocusRequest
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }

    private var started = false

    /** Ligado só para uma leitura marcada, sem microfone: ao terminar, desliga. */
    private var readingOnly = false
    private var reciting = false
    private val waiting = ArrayDeque<String?>()
    private var waitingSince = 0L
    private var talking = false
    private var afterSpeech: (() -> Unit)? = null
    private var turn = 0
    private var speech = 0
    private var wakeAt = 0L
    private var detection: Detection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        music = MusicController(this)
        spotify = SpotifySearch(this, music)
        agenda = Agenda(this)
        notes = Notes(this)
        recitals = Recitals(this)
        clock = ClockControl(this)
        transcriber = Transcriber(this)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "assistente:escuta")
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(Speaker.ATTRIBUTES).build()
        loudFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(Speaker.LOUD).build()
        speaker = Speaker(
            this, prefs,
            onStart = { id ->
                val delay = SystemClock.elapsedRealtime() - wakeAt
                Status.update { if (replyMs == 0L && id != WAIT_ID) copy(replyMs = delay) else this }
            },
            onDone = ::spoken,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RECITE) return recite(intent)
        if (intent?.action == ACTION_STOP) {
            if (reciting) interrupt() else if (!started) leave()
            return if (started && !readingOnly) START_STICKY else START_NOT_STICKY
        }
        if (readingOnly && (intent?.action != ACTION_TALK || !talking)) {
            // Ligaram a escuta durante a leitura.
            readingOnly = !begin()
            return if (readingOnly) START_NOT_STICKY else START_STICKY
        }
        if (!started && !begin()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when {
            intent?.action == ACTION_TALK -> talk()
            intent?.action == ACTION_RELOAD -> if (!talking) {
                notification().let { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, it) }
                detection?.stop()
                waitForWakeWord()
            }
            !talking && detection == null -> waitForWakeWord()
        }
        return START_STICKY
    }

    /** Falha se o Android não deixar usar o microfone agora. */
    private fun begin(): Boolean {
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Microfone não liberado em segundo plano", e)
            Status.update { copy(error = "O Android não liberou o microfone. Abra o app e toque em Ligar.") }
            leaveForeground()
            return false
        }
        ready()
        if (!talking) Status.update { copy(stage = Status.Stage.WAITING, error = null) }
        return true
    }

    private fun ready() {
        started = true
        @Suppress("WakelockTimeout") // A escuta é contínua; o usuário desliga pelo app.
        if (!wakeLock.isHeld) wakeLock.acquire()
    }

    /** O serviço iniciado em primeiro plano precisa entrar nele antes de sair. */
    private fun leave() {
        leaveForeground()
        stopSelf()
    }

    /** Deu a hora de ler. Com a escuta desligada, liga só o som, que não depende do microfone. */
    private fun recite(intent: Intent): Int {
        if (!started) {
            try {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Leitura não liberada em segundo plano", e)
                lists(intent).forEach { RecitalReceiver.notice(this, it, "O Android não deixou ler na hora.") }
                leave()
                return START_NOT_STICKY
            }
            readingOnly = true
            ready()
            Status.update { copy(stage = Status.Stage.WAITING, error = null) }
        }
        if (waiting.isEmpty()) waitingSince = SystemClock.elapsedRealtime()
        waiting += lists(intent).filter { it !in waiting }
        lists(intent).forEach { RecitalReceiver.dismiss(this, it) }
        if (!talking) reciteNext()
        return if (readingOnly) START_NOT_STICKY else START_STICKY
    }

    private fun lists(intent: Intent) = intent.getStringArrayExtra(LISTS).orEmpty().map { if (it == ALL) null else it }

    /** Espera a vez se um alarme estiver tocando. */
    private fun reciteNext() {
        if (!started || talking || waiting.isEmpty()) return
        if (clock.ringing()) {
            if (SystemClock.elapsedRealtime() - waitingSince < RINGING_MS) {
                main.postDelayed(::reciteNext, RETRY_MS)
                return
            }
            waiting.forEach { RecitalReceiver.notice(this, it, "Um alarme estava tocando na hora.") }
            waiting.clear()
            return giveUp()
        }
        val lists = waiting.toList()
        waiting.clear()
        val items = if (null in lists) notes.all() else lists.flatMap { notes.list(it!!) }.distinct()
        if (items.isEmpty()) return giveUp()
        talking = true
        reciting = true
        turn++
        val current = turn
        wakeAt = SystemClock.elapsedRealtime()
        detection?.stop()
        detection = null
        audio.requestAudioFocus(loudFocus)
        speaker.prepare()
        val text = Notes.describe(items)
        Status.update {
            copy(stage = Status.Stage.REPLYING, heard = null, reply = null, answer = Research.Answer(text, fromAi = false), heardMs = 0, replyMs = 0, error = null)
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        if (locked()) LockActivity.show(this)
        remember("Leitura marcada", "Leu o bloco de notas")
        runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 60) }.getOrNull()?.let { bell ->
            bell.startTone(ToneGenerator.TONE_PROP_ACK, 300)
            main.postDelayed(bell::release, 1_000)
        }
        main.postDelayed({ if (started && turn == current) say("Hora das suas notas.\n$text") }, 1_000)
    }

    /**
     * O Android encerra o app se um serviço iniciado em primeiro plano parar sem entrar nele.
     * O tipo curto não exige microfone e só serve para sair em ordem.
     */
    private fun leaveForeground() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        runCatching {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            stopForeground(STOP_FOREGROUND_REMOVE)
        }.onFailure { Log.w(TAG, "Saída do primeiro plano falhou", it) }
    }

    /** Não vai ler: a escuta, se ligada, segue como estava. */
    private fun giveUp() {
        if (readingOnly) waitForWakeWord()
    }

    private fun waitForWakeWord() {
        talking = false
        if (waiting.isNotEmpty()) {
            Status.update { copy(stage = Status.Stage.WAITING) }
            main.postDelayed(::reciteNext, 500)
            // Enquanto um alarme toca, a escuta continua: dá para pedir para desligá-lo.
            if (readingOnly) return
        } else if (readingOnly) {
            Status.update { copy(stage = Status.Stage.OFF) }
            return stopSelf()
        }
        Status.update { copy(stage = Status.Stage.WAITING) }
        detection = Detection().also { it.start() }
    }

    private fun talk() {
        if (talking) {
            // Um toque durante a resposta interrompe a fala ou a pesquisa.
            if (Status.current.stage != Status.Stage.LISTENING) interrupt()
            return
        }
        talking = true
        turn++
        wakeAt = SystemClock.elapsedRealtime()
        detection?.stop()
        detection = null
        prefs.wakeCount++
        audio.requestAudioFocus(focus)
        speaker.prepare()
        Status.update {
            copy(stage = Status.Stage.LISTENING, heard = null, reply = null, answer = null, heardMs = 0, replyMs = 0, error = null)
        }
        if (locked()) LockActivity.show(this)
        hear(::answer)
    }

    private fun interrupt() {
        turn++
        speech++
        if (reciting) waiting.clear()
        afterSpeech = null
        speaker.stop()
        spotify.cancel()
        finishTurn()
    }

    /** Toca o bipe e transcreve uma fala. */
    private fun hear(done: (String?, Int) -> Unit) {
        Status.voice = 0f
        Status.update { copy(stage = Status.Stage.LISTENING) }
        tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        // Espera o bipe terminar e o microfone ser liberado.
        val current = turn
        main.postDelayed({
            if (started && turn == current) {
                transcriber.listen { text, error -> if (started && turn == current) done(text, error) }
            }
        }, 250)
    }

    private fun answer(text: String?, error: Int) {
        Status.update {
            copy(
                stage = Status.Stage.REPLYING,
                heard = text,
                heardMs = SystemClock.elapsedRealtime() - wakeAt,
                transcription = transcriber.mode,
                listening = transcriber.report,
                error = if (error == 0) null else "Transcrição falhou (código $error)",
            )
        }
        if (text == null) return say(Transcriber.explain(error), Status.Scene.TALK)
        val command = CommandParser.parse(text)
        if (locked() && !allowedLocked(command)) {
            remember(text, "Pediu para desbloquear")
            return say("Desbloqueie o celular para isso.", Status.Scene.TALK)
        }
        if (command is Command.Note) return note(command.order, text)
        if (command is Command.Schedule) return schedule(command.draft, text)
        if (command is Command.Reschedule) return reschedule(command.change, text)
        if (command != Command.Cancel) remember(text, summary(command))
        when (command) {
            is Command.Play -> play(command)
            Command.Resume -> media { music.resume() }
            Command.Pause -> media { music.pause() }
            Command.Next -> media { music.next() }
            Command.Previous -> media { music.previous() }
            Command.WhatIsPlaying -> say(whatIsPlaying())
            Command.Time -> say("São ${now("H:mm")}.")
            Command.Date -> say("Hoje é ${now("EEEE, d 'de' MMMM")}.")
            Command.Name -> say("Meu nome é ${prefs.name}.")
            Command.Cancel -> finishTurn()
            is Command.ReadDay -> {
                val list = withAgenda {
                    Agenda.describe(agenda.day(command.date), command.date, LocalDateTime.now(), command.whole)
                }
                if ('\n' in list) Status.update { copy(answer = Research.Answer(list, fromAi = false)) }
                say(list)
            }
            Command.NextAppointment -> say(withAgenda(::nextAppointment))
            is Command.Search -> research(listOf(Research.Message(true, command.question)))
            is Command.Schedule, is Command.Reschedule, is Command.Note -> Unit
            is Command.Clock -> askClock(command.order)
            is Command.Volume -> volume(command.order)
            is Command.OpenApp -> openApp(command.name)
            is Command.Unknown -> say("Ainda não sei fazer isso. Se for uma pesquisa, comece com: pesquise.", Status.Scene.TALK)
        }
    }

    private fun locked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun allowedLocked(command: Command) = when (command) {
        Command.Cancel -> true
        is Command.Schedule -> prefs.scheduleLocked
        is Command.Clock -> prefs.clockLocked &&
            (command.order !is ClockOrder.StopAlarm && command.order != ClockOrder.StopTimer || clock.ringing())
        is Command.OpenApp, is Command.Reschedule -> false
        is Command.ReadDay, Command.NextAppointment -> prefs.readAgendaLocked
        is Command.Note -> allowedLocked(command.order)
        else -> prefs.answerLocked
    }

    private fun allowedLocked(order: NoteOrder) = when (order) {
        is NoteOrder.Write -> prefs.writeNotesLocked
        is NoteOrder.Read -> prefs.readNotesLocked && !order.open
        // Marcar uma leitura vale como autorizar a voz alta, então também pede o desbloqueio.
        is NoteOrder.Open, is NoteOrder.Erase, is NoteOrder.ReadAt, is NoteOrder.StopReading, NoteOrder.WhenRead -> false
    }

    private fun remember(asked: String, did: String) {
        if (prefs.keepHistory) History(this).add(History.Entry(System.currentTimeMillis(), asked, did))
    }

    private fun withAgenda(read: () -> String): String = when {
        !agenda.hasAccess() -> "Preciso da permissão da agenda. Abra o app e vá em Ajustes, Rever permissões."
        else -> runCatching(read).getOrElse {
            Log.e(TAG, "Falha ao ler a agenda", it)
            "Não consegui abrir a agenda."
        }
    }

    /** Pesquisa, responde e continua ouvindo enquanto a pessoa quiser saber mais do assunto. */
    private fun research(conversation: List<Research.Message>) {
        val key = KeyVault(this).read()
            ?: return say("Para pesquisar, abra o app e siga os passos em Ajustes, Pesquisa e perguntas.", Status.Scene.TALK)
        Status.update { copy(stage = Status.Stage.SEARCHING) }
        speaker.speak("Um instante.", WAIT_ID)
        val current = turn
        thread(name = "pesquisa") {
            val result = runCatching { Research(key).ask(conversation, LocalDate.now()) }
            main.post {
                if (!started || turn != current) return@post
                Status.update { copy(stage = Status.Stage.REPLYING) }
                result.onSuccess { answer ->
                    Status.update { copy(answer = answer) }
                    say(Research.spoken(answer.text)) {
                        hear { text, _ -> continueResearch(conversation + Research.Message(false, answer.text), text) }
                    }
                }.onFailure {
                    Log.w(TAG, "Pesquisa falhou", it)
                    Status.update { copy(answer = null) }
                    say((it as? Research.Failure)?.message ?: "Não consegui pesquisar.", Status.Scene.TALK)
                }
            }
        }
    }

    private fun continueResearch(conversation: List<Research.Message>, text: String?) {
        if (text == null || CommandParser.endsConversation(text)) return finishTurn()
        when (CommandParser.parse(text)) {
            is Command.Search, is Command.Unknown -> {
                Status.update { copy(heard = text) }
                // A tela pode ter sido bloqueada no meio da conversa.
                if (locked() && !prefs.answerLocked) return say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                research(conversation + Research.Message(true, text))
            }
            else -> {
                Status.update { copy(answer = null) }
                answer(text, 0)
            }
        }
    }

    private fun nextAppointment(): String {
        val now = LocalDateTime.now()
        val next = agenda.between(now, now.plusDays(60)).filter { !it.allDay && it.start > now }.minByOrNull { it.start }
            ?: return "Nada marcado nos próximos 60 dias."
        return "${next.title}, ${Say.day(next.start.toLocalDate(), now.toLocalDate())}, ${Say.at(next.start.toLocalTime())}."
    }

    private fun note(order: NoteOrder, asked: String) {
        runCatching {
            when (order) {
                is NoteOrder.Write -> write(order, asked)
                is NoteOrder.Read -> read(order, asked)
                is NoteOrder.Open -> {
                    if (!openable()) return
                    remember(asked, "Abriu o bloco de notas")
                    say("Abrindo suas notas.", Status.Scene.TALK) { MainActivity.openNotes(this); finishTurn() }
                }
                is NoteOrder.Erase -> erase(order, asked)
                is NoteOrder.ReadAt -> readAt(order.list, order.at, asked)
                is NoteOrder.StopReading -> stopReading(order, asked)
                NoteOrder.WhenRead -> {
                    val all = recitals.all().sortedBy { it.next }
                    say(if (all.isEmpty()) "Nenhuma leitura marcada." else all.joinToString(" ") { "${it.title()}, ${it.repeats()}." })
                }
            }
        }.onFailure(::notesFailed)
    }

    private fun notesFailed(error: Throwable) {
        Log.e(TAG, "Falha no bloco de notas", error)
        say("Não consegui usar o bloco de notas.", Status.Scene.TALK)
    }

    private fun write(order: NoteOrder.Write, asked: String) {
        val text = order.text
        if (text == null) {
            remember(asked, "Anotou um ditado")
            return dictate(order.list.orEmpty(), "Pode ditar. Quando acabar, diga pronto.")
        }
        val items = if (order.list == null) listOf(text) else NoteParser.items(text)
        notes.add(order.list.orEmpty(), items)
        remember(asked, "Anotou")
        Status.update { copy(board = listOf(Notes.title(order.list.orEmpty())) + items.take(2)) }
        val where = if (order.list == null) "" else " na lista ${order.list}"
        say("Anotei$where: ${items.joinToString(", ").trimEnd('.')}.", Status.Scene.BOARD)
    }

    /** Cada fala vira um item, já gravado, até a pessoa dizer "pronto" ou se calar. */
    private fun dictate(list: String, prompt: String, count: Int = 0, silent: Boolean = false): Unit = say(prompt, Status.Scene.TALK) {
        hear { text, error ->
            Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
            when {
                locked() && !prefs.writeNotesLocked -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                text == null && !silent -> dictate(list, "${Transcriber.explain(error)} Pode repetir.", count, silent = true)
                text == null || NoteParser.endsDictation(text) ->
                    say(if (count == 0) "Tudo bem, não anotei nada." else "Pronto. Anotei ${Notes.count(count)}.", Status.Scene.TALK)
                else -> runCatching {
                    val items = if (list.isEmpty()) listOfNotNull(NoteParser.tidy(text)) else NoteParser.items(text)
                    notes.add(list, items)
                    dictate(list, "Anotei. O que mais?", count + items.size)
                }.onFailure(::notesFailed)
            }
        }
    }

    private fun read(order: NoteOrder.Read, asked: String) {
        val list = order.list
        val items = if (list == null) notes.all() else notes.list(list)
        if (items.isEmpty() && list != null) {
            // "A lista de presidentes do Brasil" não é uma lista da pessoa, e sim uma pergunta.
            val other = CommandParser.parse(asked, notes = false)
            if (other is Command.Search && (!locked() || prefs.answerLocked)) {
                remember(asked, summary(other))
                return research(listOf(Research.Message(true, other.question)))
            }
        }
        remember(asked, "Leu o bloco de notas")
        if (order.open && openable().not()) return
        if (order.open) MainActivity.openNotes(this)
        if (items.isEmpty()) {
            val others = notes.lists().joinToString(", ") { it.replace(Regex("^d[aeo]s? "), "") }
            val hint = if (list == null || others.isEmpty()) "" else " Suas listas são: $others."
            return say(if (list == null) "Seu bloco de notas está vazio." else "Não há nada na lista $list.$hint", Status.Scene.TALK)
        }
        val text = Notes.describe(items)
        Status.update { copy(answer = Research.Answer(text, fromAi = false)) }
        say(text)
    }

    private fun readAt(list: String?, at: ClockOrder.Alarm, asked: String, tries: Int = 0) {
        val time = at.time
        if (time == null) {
            if (tries > 1) return say("Não entendi a hora, então não marquei.", Status.Scene.TALK)
            return say(if (tries == 0) "A que horas?" else "Não entendi. A que horas?", Status.Scene.TALK) {
                hear { text, _ ->
                    Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                    when {
                        locked() -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                        text != null && AppointmentParser.confirmation(text) == false -> say("Tudo bem, não marquei.", Status.Scene.TALK)
                        else -> runCatching {
                            readAt(list, if (text == null) at else ClockParser.complete(at, text, LocalDateTime.now()), asked, tries + 1)
                        }.onFailure(::notesFailed)
                    }
                }
            }
        }
        val now = LocalDateTime.now()
        val new = recitals.add(list, time, at.days, at.date, now) ?: return say("Esse horário já passou.", Status.Scene.TALK)
        RecitalReceiver.check(this)
        remember(asked, "Marcou hora para ler as notas")
        Status.update { copy(board = listOf(new.title(), new.repeats(), "ler em voz alta")) }
        val first = if (at.days.isEmpty()) "" else " A primeira vez é ${ClockTalk.moment(new.next, now)}."
        val empty = (if (list == null) notes.all() else notes.list(list)).isEmpty()
        val warn = if (empty) " Por enquanto não há nada anotado aí. Se continuar assim, fico quieto." else ""
        say("Combinado. Vou ler ${Recital.what(list)} ${new.repeats()}, mesmo com a tela bloqueada.$first$warn", Status.Scene.BOARD)
    }

    private fun stopReading(order: NoteOrder.StopReading, asked: String) {
        val scope = if (order.list == null) recitals.all() else recitals.of(order.list)
        // "Das 7" pode ser das 19.
        val found = if (order.time == null) scope else scope.filter { it.time == order.time }
            .ifEmpty { scope.filter { it.time.hour % 12 == order.time.hour % 12 && it.time.minute == order.time.minute } }
        if (found.isEmpty()) return say("Não encontrei essa leitura marcada.", Status.Scene.TALK)
        recitals.remove(found)
        RecitalReceiver.check(this)
        remember(asked, "Desmarcou a leitura das notas")
        val which = found.joinToString("; ") { "${it.title()}, ${it.repeats()}" }
        say("Pronto. Não vou mais ler: $which. As notas continuam guardadas.", Status.Scene.TALK)
    }

    private fun erase(order: NoteOrder.Erase, asked: String) {
        val scope = if (order.list == null) notes.all() else notes.list(order.list)
        val where = if (order.list == null) "no bloco de notas" else "na lista ${order.list}"
        if (scope.isEmpty()) return say("Não há nada $where.", Status.Scene.TALK)
        if (order.all) {
            val lists = if (order.list == null && scope.any { it.list.isNotEmpty() }) ", contando as listas" else ""
            return confirmErase(scope, "Isso apaga ${Notes.count(scope.size)} $where$lists. Posso apagar?", asked)
        }
        if (order.last) return confirmErase(listOf(scope.maxBy { it.id }), "${scope.maxBy { it.id }.text.trimEnd('.')}. Posso apagar?", asked)
        val said = order.text ?: return say("Diga qual. Por exemplo: apague a nota do leite.", Status.Scene.TALK)
        val found = Notes.match(scope, said)
        when (found.size) {
            0 -> say("Não encontrei $said $where.", Status.Scene.TALK)
            1 -> confirmErase(found, "${found[0].text.trimEnd('.')}. Posso apagar?", asked)
            else -> say("Encontrei ${found.size} com $said: ${found.take(3).joinToString("; ") { it.text }}. Peça de novo, dizendo mais palavras.", Status.Scene.TALK)
        }
    }

    private fun confirmErase(items: List<Notes.Item>, question: String, asked: String, again: Boolean = false): Unit = say(question, Status.Scene.TALK) {
        hear { text, _ ->
            Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
            when {
                locked() -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                text != null && NoteParser.confirmsErase(text) == true -> runCatching {
                    notes.remove(items)
                    remember(asked, "Apagou ${Notes.count(items.size)} do bloco de notas")
                    say("Pronto, apaguei.", Status.Scene.TALK)
                }.onFailure(::notesFailed)
                !again && (text == null || NoteParser.confirmsErase(text) == null) -> confirmErase(items, "Não entendi. $question", asked, again = true)
                else -> say("Tudo bem, não apaguei.", Status.Scene.TALK)
            }
        }
    }

    private fun schedule(draft: Draft, asked: String) {
        if (!agenda.hasAccess() || agenda.target() == null) {
            remember(asked, "Não marcou: sem acesso à agenda")
            return say(withAgenda { "Não encontrei uma agenda para marcar. Confira sua conta no Google Agenda." })
        }
        val dialog = AppointmentDialog(draft) { start, end ->
            // Avisar do conflito revela a agenda, então segue a mesma regra de lê-la em voz alta.
            if (locked() && !prefs.readAgendaLocked) {
                null
            } else {
                runCatching { agenda.between(start, end).firstOrNull { !it.allDay }?.title }.getOrNull()
            }
        }
        follow(dialog, dialog.open(LocalDateTime.now()), asked)
    }

    private fun follow(dialog: AppointmentDialog, step: AppointmentDialog.Turn, asked: String) {
        when (step) {
            is AppointmentDialog.Turn.Ask -> say(step.text, Status.Scene.TALK) {
                hear { text, _ ->
                    Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                    follow(dialog, dialog.answer(text, LocalDateTime.now()), asked)
                }
            }
            is AppointmentDialog.Turn.Stop -> {
                remember(asked, "Não marcou")
                say(step.text, Status.Scene.TALK)
            }
            is AppointmentDialog.Turn.Save -> {
                val saved = runCatching { agenda.add(step.title, step.start, step.end, step.repeat) }
                    .onFailure { Log.e(TAG, "Falha ao marcar", it) }.getOrDefault(false)
                val moment = step.start.format(DateTimeFormatter.ofPattern("d/M 'às' H:mm"))
                remember(asked, if (saved) "Marcou: ${step.title}, ${step.repeat?.let { it.say(step.start.toLocalDate()) + ", a partir de " }.orEmpty()}$moment" else "Não conseguiu marcar")
                if (!saved) return say("Não consegui marcar. Confira no Google Agenda.", Status.Scene.TALK)
                Status.update { copy(board = Say.board(step.title, step.start, step.repeat)) }
                say(step.text, Status.Scene.BOARD)
            }
        }
    }

    private fun reschedule(change: Change, asked: String) {
        if (!agenda.hasAccess()) {
            remember(asked, "Não mudou: sem acesso à agenda")
            return say(withAgenda { "" }, Status.Scene.TALK)
        }
        val dialog = ChangeDialog(change, agenda::between, agenda::hasGuests)
        followChange(asked) { dialog.open(it) to dialog }
    }

    private fun followChange(asked: String, next: (LocalDateTime) -> Pair<ChangeDialog.Turn, ChangeDialog>) {
        // Mudar e apagar só com o celular desbloqueado, mesmo que a tela apague no meio da conversa.
        if (locked()) {
            remember(asked, "Não mudou: celular bloqueado")
            return say("Desbloqueie o celular para isso.", Status.Scene.TALK)
        }
        val (step, dialog) = runCatching { next(LocalDateTime.now()) }.getOrElse {
            Log.e(TAG, "Falha ao ler a agenda", it)
            remember(asked, "Não conseguiu abrir a agenda")
            return say("Não consegui abrir a agenda.", Status.Scene.TALK)
        }
        when (step) {
            is ChangeDialog.Turn.Ask -> say(step.text, Status.Scene.TALK) {
                hear { text, _ ->
                    Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                    followChange(asked) { dialog.answer(text, it) to dialog }
                }
            }
            is ChangeDialog.Turn.Stop -> {
                remember(asked, "Não mudou a agenda")
                say(step.text, Status.Scene.TALK)
            }
            is ChangeDialog.Turn.Drop -> changed(asked, "Desmarcou", "desmarcado", step.text, step.event.title, step.event.start) { agenda.remove(step.event) }
            is ChangeDialog.Turn.DropAll ->
                changed(asked, "Desmarcou todos a partir deste", "todos desmarcados", step.text, step.event.title, step.event.start) { agenda.removeFrom(step.event) }
            is ChangeDialog.Turn.Move ->
                changed(asked, "Remarcou", "remarcado", step.text, step.event.title, step.start) { agenda.move(step.event, step.start, step.end) }
        }
    }

    private fun changed(asked: String, did: String, board: String, done: String, title: String, start: LocalDateTime, change: () -> Boolean) {
        val ok = runCatching(change).onFailure { Log.e(TAG, "Falha ao mudar a agenda", it) }.getOrDefault(false)
        val moment = start.format(DateTimeFormatter.ofPattern("d/M 'às' H:mm"))
        remember(asked, if (ok) "$did: $title, $moment" else "Não confirmou a mudança: $title")
        if (!ok) return say("Não consegui confirmar a mudança. Confira no Google Agenda.", Status.Scene.TALK)
        Status.update { copy(board = Say.board(title, start).take(2) + board) }
        say(done, Status.Scene.BOARD)
    }

    private fun askClock(order: ClockOrder) {
        when (order) {
            is ClockOrder.Alarm -> alarm(order)
            is ClockOrder.Timer -> timer(order)
            ClockOrder.NextAlarm -> {
                val next = clock.next() ?: return say("Nenhum alarme marcado.")
                say("O próximo alarme é ${ClockTalk.moment(next, LocalDateTime.now())}.")
            }
            is ClockOrder.StopAlarm -> stopAlarm(order.time)
            ClockOrder.StopTimer -> {
                if (clock.ringing()) return silence(clock::silenceTimer)
                if (openable()) say("Abri o relógio para você cancelar o timer.", Status.Scene.TALK) { clock.showTimers(); finishTurn() }
            }
            ClockOrder.Snooze -> {
                if (!clock.ringing()) return say("Nenhum alarme está tocando.", Status.Scene.TALK)
                silence(clock::snooze, "Certo, daqui a pouco ele toca de novo.")
            }
        }
    }

    private fun alarm(order: ClockOrder.Alarm, asked: Int = 0) {
        val now = LocalDateTime.now()
        val first = order.first(now)
        if (first == null) {
            if (asked > 1) return say("Não entendi a hora, então não marquei.", Status.Scene.TALK)
            return say(if (asked == 0) "Para que horas?" else "Não entendi. Para que horas?", Status.Scene.TALK) {
                hear { text, _ ->
                    Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                    if (text != null && AppointmentParser.confirmation(text) == false) {
                        say("Tudo bem, não marquei.", Status.Scene.TALK)
                    } else {
                        alarm(if (text == null) order else ClockParser.complete(order, text, LocalDateTime.now()), asked + 1)
                    }
                }
            }
        }
        if (order.date != null && order.date != first.toLocalDate()) {
            val why = if (order.date == now.toLocalDate()) {
                "Esse horário já passou hoje."
            } else {
                "O relógio só marca alarme para as próximas 24 horas ou que se repete na semana. Para esse dia, peça para marcar um compromisso."
            }
            return say(why, Status.Scene.TALK)
        }
        if (!openable()) return
        if (!clock.set(order)) return say("Não consegui falar com o relógio deste celular.", Status.Scene.TALK)
        val moment = ClockTalk.moment(first, now)
        // Se deu certo, o próximo alarme do celular é este ou um que toca antes.
        await({ clock.next().let { it != null && it <= first } }) { sure ->
            if (!sure) return@await say("Pedi ao relógio, mas não consegui confirmar o alarme. Confira no app Relógio.", Status.Scene.TALK)
            val repeats = if (order.days.isEmpty()) "" else ", ${ClockTalk.repeats(order.days)}"
            Status.update { copy(board = listOfNotNull(order.label ?: "Alarme", moment, repeats.removePrefix(", ").ifEmpty { null })) }
            say(if (repeats.isEmpty()) "Alarme marcado para $moment." else "Alarme marcado$repeats. O primeiro é $moment.", Status.Scene.BOARD)
        }
    }

    private fun timer(order: ClockOrder.Timer, asked: Int = 0) {
        val seconds = order.seconds
        if (seconds == null) {
            if (asked > 1) return say("Não entendi o tempo, então não comecei.", Status.Scene.TALK)
            return say(if (asked == 0) "De quanto tempo?" else "Não entendi. De quanto tempo?", Status.Scene.TALK) {
                hear { text, _ ->
                    Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                    if (text != null && AppointmentParser.confirmation(text) == false) {
                        say("Tudo bem.", Status.Scene.TALK)
                    } else {
                        timer(if (text == null) order else ClockParser.complete(order, text), asked + 1)
                    }
                }
            }
        }
        if (!openable()) return
        if (!clock.set(order)) return say("Não consegui falar com o relógio deste celular.", Status.Scene.TALK)
        // O Android não informa os timers dos outros apps, então aqui não dá para confirmar.
        say("Pedi ao relógio um timer de ${ClockTalk.length(seconds)}.", Status.Scene.TALK)
    }

    private fun stopAlarm(time: LocalTime?) {
        if (clock.ringing()) return silence(clock::silence)
        val next = clock.next() ?: return say("Nenhum alarme marcado.")
        if (!openable()) return
        // "Das 7" pode ser das 19.
        val same = time == null || time == next.toLocalTime() || time.plusHours(12) == next.toLocalTime()
        if (!same || !clock.dismiss(next)) return pickAlarm()
        val moment = ClockTalk.moment(next, LocalDateTime.now())
        await({ clock.next() != next }) { gone -> if (gone) say("Certo, o alarme de $moment não vai tocar.") else pickAlarm() }
    }

    private fun pickAlarm() = say("Abri o relógio para você escolher o alarme.", Status.Scene.TALK) {
        clock.showAlarms()
        finishTurn()
    }

    /** Só mexe no que está tocando agora, nunca nos próximos alarmes. */
    private fun silence(ask: () -> Boolean, done: String = "Pronto.") {
        if (!openable()) return
        ask()
        await({ !clock.ringing() }) { quiet ->
            say(if (quiet) done else "Não consegui desligar. Use o botão na tela.", Status.Scene.TALK)
        }
    }

    private fun volume(order: VolumeOrder) {
        val control = VolumeControl(this)
        val label = order.sound.label
        val refused = "O Android não deixou mudar esse volume. Veja se o Não perturbe está ligado."
        // No mudo a voz do assistente também some, então ele avisa antes.
        if (order.level == 0 && order.sound == VolumeOrder.Sound.MEDIA) {
            return say("Deixando sem som. Eu também fico mudo.", Status.Scene.TALK) {
                control.apply(order)
                finishTurn()
            }
        }
        if (!control.apply(order)) return say(refused, Status.Scene.TALK)
        val real = control.now(order.sound)
        // O celular tem poucos degraus: 50% pode virar 53%, e repetir o que foi pedido soa melhor.
        val now = order.level?.takeIf { it > 0 && abs(it - real) < 8 } ?: real
        say(if (now == 100) "$label no máximo." else if (now == 0) "$label no zero." else "$label em $now%.", Status.Scene.TALK)
    }

    private fun openApp(name: String) {
        val apps = Apps(this)
        val app = apps.find(name) ?: return say("Não encontrei $name neste celular.", Status.Scene.TALK)
        if (!openable()) return
        say("Abrindo ${app.label}.", Status.Scene.TALK) {
            if (!apps.open(app)) Status.update { copy(error = "Não consegui abrir ${app.label}") }
            finishTurn()
        }
    }

    private fun openable(): Boolean {
        if (ClockControl.canOpenApps(this)) return true
        say(NOT_ASSISTANT, Status.Scene.TALK)
        return false
    }

    /** Espera até três segundos por [done] e segue com o resultado, se a conversa ainda for a mesma. */
    private fun await(done: () -> Boolean, then: (Boolean) -> Unit) {
        val current = turn
        val limit = SystemClock.elapsedRealtime() + CONFIRM_MS
        main.postDelayed(object : Runnable {
            override fun run() {
                if (!started || turn != current) return
                val ok = done()
                if (ok || SystemClock.elapsedRealtime() > limit) then(ok) else main.postDelayed(this, 150)
            }
        }, 300)
    }

    private fun summary(command: Command) = when (command) {
        is Command.Play -> "Pediu ao Spotify"
        Command.Resume -> "Continuou a música"
        Command.Pause -> "Pausou a música"
        Command.Next -> "Pulou a faixa"
        Command.Previous -> "Voltou a faixa"
        Command.WhatIsPlaying -> "Disse o que estava tocando"
        Command.Time -> "Disse a hora"
        Command.Date -> "Disse a data"
        Command.Name -> "Disse o próprio nome"
        Command.Cancel -> "Cancelou"
        is Command.ReadDay, Command.NextAppointment -> "Consultou a agenda"
        is Command.Note -> "Usou o bloco de notas"
        is Command.Schedule -> "Marcou um compromisso"
        is Command.Reschedule -> "Mudou um compromisso"
        is Command.Search -> "Pesquisou na internet"
        is Command.Clock -> "Falou com o relógio"
        is Command.Volume -> if (command.order.level == null && command.order.change == null) "Disse o volume" else "Mudou o volume"
        is Command.OpenApp -> "Abriu um app"
        is Command.Unknown -> "Ainda não sabe fazer isso"
    }

    private fun now(pattern: String): String =
        LocalDateTime.now().format(DateTimeFormatter.ofPattern(pattern, Locale.forLanguageTag("pt-BR")))

    private fun whatIsPlaying() = when {
        !music.hasAccess() -> "Preciso da permissão de controle de música para saber."
        else -> music.nowPlaying()?.let { "Está tocando $it." } ?: "Não há nada tocando."
    }

    /** Devolve o áudio ao player antes do comando, para ele não retomar sozinho uma pausa. */
    private fun media(action: () -> Unit) {
        audio.abandonAudioFocusRequest(focus)
        action()
        finishTurn()
    }

    /** Só diz que deu certo depois de ouvir a música começar; aí não precisa dizer nada. */
    private fun play(order: Command.Play) {
        val name = (order.song ?: order.query) + order.artist?.takeIf { order.song != null }?.let { ", de $it" }.orEmpty()
        // O Spotify só começa com a tela dele à vista: já pede a digital enquanto fala, para não perder tempo.
        val unlock = locked() && music.spotifyVersion() != null && ClockControl.canOpenApps(this)
        if (unlock) LockActivity.show(this, unlock = true)
        say(if (unlock) "Desbloqueie e eu toco $name." else "Procurando $name.", Status.Scene.TALK) { search(order) }
    }

    private fun search(order: Command.Play) {
        audio.abandonAudioFocusRequest(focus)
        val others = transcriber.others.mapNotNull { CommandParser.parse(it) as? Command.Play }
        spotify.play(order, others) { result ->
            Status.update { copy(music = spotify.report) }
            if (!started) return@play
            val answer = when (result) {
                SpotifySearch.Result.PLAYING -> return@play finishTurn()
                SpotifySearch.Result.OPENED -> if (prefs.learnMusic && MusicMemory(this).size() > 0) {
                    "Ainda não conheço essa. Toque nela no Spotify e, da próxima vez, eu toco sozinho."
                } else {
                    "Abri no Spotify, mas não consegui dar o play. Toque na música para começar."
                }
                SpotifySearch.Result.UNSURE ->
                    "Pedi ao Spotify. Para eu conferir se tocou, permita o controle de música em Ajustes, Rever permissões."
                SpotifySearch.Result.LOCKED -> "O celular continuou bloqueado, então não toquei nada."
                SpotifySearch.Result.NOT_ALLOWED -> NOT_ASSISTANT
                SpotifySearch.Result.NOT_INSTALLED -> "Não consegui abrir o Spotify neste celular."
            }
            say(answer, Status.Scene.TALK)
        }
    }

    /** Fala e mostra [text]. Com a coruja na tela, a voz começa junto com a explosão do caldeirão. */
    private fun say(text: String, scene: Status.Scene = Status.Scene.CAULDRON, then: () -> Unit = ::finishTurn) {
        val id = (++speech).toString()
        Status.update { copy(reply = text, scene = scene, sceneId = speech) }
        afterSpeech = then
        val waits = scene == Status.Scene.CAULDRON && prefs.skin.scenic && SceneView.watched
        if (!waits) return speak(text, id)
        val boom = if (Status.current.answer != null) SceneStage.FULL_BOOM else SceneStage.SHORT_BOOM
        main.postDelayed({ if (started && id == speech.toString() && afterSpeech != null) speak(text, id) }, (boom * 1000).toLong())
    }

    private fun speak(text: String, id: String) {
        speaker.speak(text, id, loud = reciting)
        main.postDelayed({
            if (id == speech.toString() && afterSpeech != null) speaker.stop()
            spoken(id)
        }, SPEECH_TIMEOUT_MS + (text.length * 100L / prefs.speed).toLong())
    }

    private fun spoken(id: String?) {
        main.post {
            if (!started || id != speech.toString()) return@post
            val next = afterSpeech ?: return@post
            afterSpeech = null
            next()
        }
    }

    private fun finishTurn() {
        audio.abandonAudioFocusRequest(focus)
        if (reciting) {
            reciting = false
            audio.abandonAudioFocusRequest(loudFocus)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        }
        waitForWakeWord()
    }

    override fun onDestroy() {
        started = false
        spotify.cancel()
        main.removeCallbacksAndMessages(null)
        detection?.stop()
        transcriber.stop()
        speaker.shutdown()
        tone.release()
        audio.abandonAudioFocusRequest(focus)
        audio.abandonAudioFocusRequest(loudFocus)
        if (wakeLock.isHeld) wakeLock.release()
        Status.update { copy(stage = Status.Stage.OFF) }
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Escuta ativa", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (reciting || readingOnly) "Lendo suas notas" else "${prefs.name} está ouvindo")
            .setContentText(if (reciting || readingOnly) "Na hora que você marcou" else "Diga “${prefs.call}”")
            .setContentIntent(open)
            .setOngoing(true)
            .apply {
                if (!reciting) return@apply
                val stop = Intent(this@VoiceService, VoiceService::class.java).setAction(ACTION_STOP)
                val tap = PendingIntent.getForegroundService(this@VoiceService, 1, stop, PendingIntent.FLAG_IMMUTABLE)
                addAction(Notification.Action.Builder(null, "Parar", tap).build())
            }
            .build()
    }

    /** Lê o microfone em uma thread própria até ouvir a palavra de ativação ou ser parada. */
    private inner class Detection {
        @Volatile private var active = true
        private var worker: Thread? = null

        fun start() {
            worker = thread(name = "escuta") {
                try {
                    if (listen()) main.post { if (active && started) talk() }
                } catch (e: Exception) {
                    Log.e(TAG, "Falha na escuta", e)
                    Status.update { copy(error = "Falha na escuta: ${e.message}") }
                    main.postDelayed({
                        if (active && started && detection === this) {
                            detection = null
                            waitForWakeWord()
                        }
                    }, RETRY_MS)
                }
            }
        }

        fun stop() {
            active = false
            worker?.join(500)
        }

        @SuppressLint("MissingPermission") // Conferida em launch(), antes de o serviço existir.
        private fun listen(): Boolean {
            val threshold = prefs.threshold / 100f
            val rate = WakeWordDetector.SAMPLE_RATE
            val format = AudioFormat.ENCODING_PCM_16BIT
            val size = maxOf(
                AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, format),
                WakeWordDetector.CHUNK * 2 * 8,
            )
            detector().use { detector ->
                val record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, format, size,
                )
                try {
                    check(record.state == AudioRecord.STATE_INITIALIZED) { "microfone indisponível" }
                    record.startRecording()
                    val chunk = ShortArray(WakeWordDetector.CHUNK)
                    while (active) {
                        val read = record.read(chunk, 0, chunk.size)
                        check(read == chunk.size || !active) { "leitura do microfone retornou $read" }
                        if (active && detector.process(chunk) >= threshold) return true
                    }
                } finally {
                    record.release()
                }
            }
            return false
        }

        private fun detector(): WakeWordDetector {
            val taught = if (prefs.nameTaught) NameModel.load(NameModel.file(this@VoiceService)) else null
            val ready = if (taught == null) asset("hey_jarvis_v0.1.onnx") else null
            return WakeWordDetector(asset("melspectrogram.onnx"), asset("embedding_model.onnx"), ready, taught)
        }

        private fun asset(name: String) = assets.open(name).use { it.readBytes() }
    }

    companion object {
        private const val TAG = "Assistente"
        private const val CHANNEL = "escuta"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TALK = "app.assistente.TALK"
        private const val ACTION_RECITE = "app.assistente.RECITE"
        private const val ACTION_STOP = "app.assistente.STOP"
        private const val LISTS = "listas"
        private const val ALL = "*"
        private const val RINGING_MS = 10 * 60_000L
        private const val ACTION_RELOAD = "app.assistente.RELOAD"
        private const val SPEECH_TIMEOUT_MS = 20_000L
        private const val NOT_ASSISTANT =
            "Para isso, escolha este app como assistente do celular. Abra o app e vá em Ajustes, Rever permissões."
        private const val WAIT_ID = "espera"
        private const val CONFIRM_MS = 3_000L
        private const val RETRY_MS = 3_000L

        fun start(context: Context) = launch(context, null)

        fun talk(context: Context) = launch(context, ACTION_TALK)

        fun reciting(context: Context, lists: List<String?>): Intent = Intent(context, VoiceService::class.java).setAction(ACTION_RECITE)
            .putExtra(LISTS, lists.map { it ?: ALL }.toTypedArray())

        /** Falso se o Android não deixar ligar o serviço agora. */
        fun recite(context: Context, lists: List<String?>) = runCatching { context.startForegroundService(reciting(context, lists)) }
            .onFailure { Log.w(TAG, "Leitura não iniciada", it) }.isSuccess

        /** Passa a atender pelo chamado atual, se a escuta estiver ligada. */
        fun reload(context: Context) {
            if (Status.current.running) launch(context, ACTION_RELOAD)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VoiceService::class.java))
        }

        fun batteryPercent(context: Context): Int = context.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        private fun launch(context: Context, action: String?) {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Status.update { copy(error = "Falta permitir o microfone") }
                return
            }
            try {
                context.startForegroundService(Intent(context, VoiceService::class.java).setAction(action))
            } catch (e: RuntimeException) {
                Log.w(TAG, "Serviço não iniciado", e)
                Status.update { copy(error = "O Android não deixou iniciar a escuta. Abra o app e toque em Ligar.") }
            }
        }
    }
}
