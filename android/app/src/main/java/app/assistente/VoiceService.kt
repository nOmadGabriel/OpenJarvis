package app.assistente

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
    private lateinit var cues: Cues

    /** Quantas vezes seguidas ele ouviu só o próprio nome. */
    private var called = 0

    private var started = false

    /** Ligado só para uma leitura marcada, sem microfone: ao terminar, desliga. */
    private var readingOnly = false
    private var reciting = false
    private val waiting = ArrayDeque<Long?>()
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
        cues = Cues(this, prefs)
        registerReceiver(unplugged, IntentFilter(Intent.ACTION_POWER_DISCONNECTED))
        transcriber = Transcriber(this) { cues.ready() }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "assistente:escuta")
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(Speaker.ATTRIBUTES).build()
        loudFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(Speaker.LOUD).build()
        speaker = Speaker(
            this, prefs,
            onStart = { id ->
                Diary.sounded(id)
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
            intent?.action == ACTION_TALK -> talk("Chamado pelo botão")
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
            Diary.problem("Microfone não liberado em segundo plano", e)
            Status.update { copy(error = "O Android não liberou o microfone. Abra o app e toque em Ligar.") }
            leaveForeground()
            return false
        }
        ready()
        if (!talking) Status.update { copy(stage = Status.Stage.WAITING, error = null) }
        return true
    }

    /** Carregar estraga a medição da bateria, então ela recomeça ao tirar da tomada. */
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            prefs.batteryStart = batteryPercent(context)
            prefs.batteryStartAt = System.currentTimeMillis()
            prefs.wakeCount = 0
        }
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
                Diary.problem("Leitura não liberada em segundo plano", e)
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

    private fun lists(intent: Intent) = intent.getStringArrayExtra(LISTS).orEmpty().map { it.toLongOrNull() }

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
        val items = (if (null in lists) notes.all() else lists.mapNotNull { notes.get(it!!) }).filter { it.lines.isNotEmpty() }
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
            copy(stage = Status.Stage.REPLYING, heard = null, reply = null, answer = Research.Answer(text, fromAi = false), heardMs = 0, replyMs = 0, silenceMs = 0, error = null)
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        if (locked()) LockActivity.show(this)
        remember("Leitura marcada", "Leu o bloco de notas")
        Diary.begin("Leitura marcada, tela ${if (locked()) "bloqueada" else "livre"}", clinic = prefs.skin == Skin.CLINIC, personal = true)
        runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 60) }.getOrNull()?.let { bell ->
            bell.startTone(ToneGenerator.TONE_PROP_ACK, 300)
            main.postDelayed(bell::release, 1_000)
        }
        main.postDelayed({ if (started && turn == current) say((if (items.size == 1) "Hora da sua nota.\n" else "Hora das suas notas.\n") + text) }, 1_000)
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
        }.onFailure { Diary.problem("Saída do primeiro plano falhou", it) }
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

    private fun talk(how: String) {
        if (talking) {
            // Um toque durante a resposta interrompe a fala ou a pesquisa.
            if (Status.current.stage != Status.Stage.LISTENING) interrupt()
            return
        }
        talking = true
        turn++
        called = 0
        wakeAt = SystemClock.elapsedRealtime()
        detection?.stop()
        detection = null
        prefs.wakeCount++
        Diary.begin("$how, tela ${if (locked()) "bloqueada" else "livre"}", clinic = prefs.skin == Skin.CLINIC)
        audio.requestAudioFocus(focus)
        speaker.prepare()
        Status.update {
            copy(stage = Status.Stage.LISTENING, heard = null, reply = null, answer = null, heardMs = 0, replyMs = 0, silenceMs = 0, error = null)
        }
        if (locked()) LockActivity.show(this)
        hear(CommandParser::complete, done = ::answer)
    }

    private fun interrupt() {
        Diary.add("Interrompido por um toque")
        turn++
        speech++
        if (reciting) waiting.clear()
        afterSpeech = null
        speaker.stop()
        spotify.cancel()
        finishTurn()
    }

    /** Avisa que vai ouvir e transcreve uma fala. Com [free], o nome do assistente pode ser a resposta, como em um título. */
    private fun hear(
        complete: (String) -> Boolean = { false }, dictation: Boolean = false, free: Boolean = dictation, done: (String?, Int) -> Unit,
    ) {
        Status.voice = 0f
        Status.words = ""
        Status.ready = false
        Status.update { copy(stage = Status.Stage.LISTENING) }
        if (prefs.cueStrip && !Status.home && !locked()) AssistantService.showStrip()
        val rang = SystemClock.elapsedRealtime()
        val wait = cues.opening()
        fun clean(text: String) = if (free) text else Called.strip(text, prefs.name)
        // Espera o toque terminar, para ele não entrar no microfone.
        val current = turn
        main.postDelayed({
            if (started && turn == current) {
                val began = SystemClock.elapsedRealtime()
                transcriber.listen({ complete(clean(it)) }) { raw, error ->
                    if (!started || turn != current) return@listen
                    cues.closing()
                    val text = raw?.let(::clean)
                    if (text != null && text.isEmpty()) {
                        Diary.add("Ouviu só o nome")
                        if (++called > MAX_CALLED) return@listen finishTurn()
                        Status.update { copy(stage = Status.Stage.REPLYING) }
                        return@listen say("Estou ouvindo.", Status.Scene.TALK) { hear(complete, dictation, free, done) }
                    }
                    called = 0
                    if (Diary.on) {
                        val private = text != null && Diary.isPersonal(understand(text), text)
                        val time = "escuta de ${SystemClock.elapsedRealtime() - began} ms, ${transcriber.waited} ms depois da última palavra" +
                            if (transcriber.readyAt == 0L) "" else ", pronto ${transcriber.readyAt - rang} ms depois do começo do toque"
                        Diary.heard(text, "$time, código $error (${transcriber.report})", private, dictation)
                    }
                    done(text, error)
                }
            }
        }, wait)
    }

    private fun understand(text: String): Command {
        val titles = runCatching { notes.all().map { it.title } }.getOrDefault(emptyList())
        val found = CommandParser.parse(text, titles = titles)
        if (found !is Command.Unknown) return found
        val order = NoteParser.looseErase(text) ?: NoteParser.looseAdd(text) ?: NoteOrder.Unclear.takeIf { NoteParser.mentions(text, titles) }
        return order?.let { Command.Note(it) } ?: Ask.guess(text)
    }

    private fun answer(text: String?, error: Int) {
        Status.update {
            copy(
                stage = Status.Stage.REPLYING,
                heard = text,
                heardMs = SystemClock.elapsedRealtime() - wakeAt,
                silenceMs = transcriber.waited,
                transcription = transcriber.mode,
                listening = transcriber.report,
                error = if (error == 0) null else "Transcrição falhou (código $error)",
            )
        }
        if (text == null) return say(Transcriber.explain(error), Status.Scene.TALK)
        val command = understand(text)
        Diary.about(Diary.isPersonal(command, text))
        Diary.add("Entendeu: ${Diary.describe(command)}")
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
            Command.Cancel -> goodbye(text)
            is Command.ReadDay -> {
                val list = withAgenda {
                    Agenda.describe(agenda.day(command.date), command.date, LocalDateTime.now(), command.whole)
                }
                if ('\n' in list) Status.update { copy(answer = Research.Answer(list, fromAi = false)) }
                say(list)
            }
            Command.NextAppointment -> say(withAgenda(::nextAppointment))
            // No Consultório, uma frase solta pode falar de um paciente: só pesquisa sem perguntar o que foi pedido às claras.
            is Command.Search -> if (prefs.skin == Skin.CLINIC && CommandParser.parse(text) is Command.Unknown) {
                offerResearch(command.question)
            } else {
                research(listOf(Research.Message(true, command.question)))
            }
            Command.Topic -> askTopic()
            is Command.Doubt -> offerResearch(command.text)
            Command.Greeting -> say("Olá! Como posso ajudar?", Status.Scene.TALK)
            is Command.Schedule, is Command.Reschedule, is Command.Note -> Unit
            is Command.Clock -> askClock(command.order)
            is Command.Volume -> volume(command.order)
            is Command.OpenApp -> openApp(command.name)
            is Command.Unknown -> say(CANNOT, Status.Scene.TALK)
        }
    }

    private fun locked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun allowedLocked(command: Command) = when (command) {
        Command.Cancel -> true
        is Command.Schedule -> prefs.scheduleLocked
        is Command.Clock -> prefs.clockLocked &&
            (command.order !is ClockOrder.StopAlarm && command.order != ClockOrder.StopTimer || clock.ringing()) && command.order !is ClockOrder.ChangeAlarm
        is Command.OpenApp, is Command.Reschedule -> false
        is Command.ReadDay, Command.NextAppointment -> prefs.readAgendaLocked
        is Command.Note -> allowedLocked(command.order)
        else -> prefs.answerLocked
    }

    private fun allowedLocked(order: NoteOrder) = when (order) {
        is NoteOrder.Write, is NoteOrder.Edit -> prefs.writeNotesLocked
        NoteOrder.Unclear -> true
        is NoteOrder.Read -> prefs.readNotesLocked && !order.open
        // Marcar uma leitura vale como autorizar a voz alta, então também pede o desbloqueio.
        is NoteOrder.Open, is NoteOrder.Erase, is NoteOrder.ReadAt, is NoteOrder.StopReading, NoteOrder.WhenRead, NoteOrder.Titles -> false
    }

    private fun remember(asked: String, did: String) {
        if (prefs.keepHistory) History(this).add(History.Entry(System.currentTimeMillis(), asked, did))
    }

    private fun withAgenda(read: () -> String): String = when {
        !agenda.hasAccess() -> "Preciso da permissão da agenda. Abra o app e vá em Ajustes, Rever permissões."
        else -> runCatching(read).getOrElse {
            Diary.problem("Falha ao ler a agenda", it)
            "Não consegui abrir a agenda."
        }
    }

    private fun askTopic() = say("Sobre o quê?", Status.Scene.TALK) {
        hear(free = true) { text, _ ->
            Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
            when {
                locked() && !prefs.answerLocked -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                text == null || CommandParser.endsConversation(text) -> say("Tudo bem.", Status.Scene.TALK)
                else -> research(listOf(Research.Message(true, "Pesquise sobre: $text")))
            }
        }
    }

    private fun offerResearch(said: String) = say("Entendi: ${said.trimEnd('.', '?')}. Quer que eu pesquise isso?", Status.Scene.TALK) {
        hear(CommandParser::answers) { text, _ ->
            Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
            when {
                locked() && !prefs.answerLocked -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                text != null && AppointmentParser.confirmation(text) == true -> research(listOf(Research.Message(true, said)))
                text == null || AppointmentParser.confirmation(text) == false || CommandParser.endsConversation(text) -> say("Tudo bem.", Status.Scene.TALK)
                // Em vez de responder, a pessoa disse de novo o que quer.
                else -> answer(text, 0)
            }
        }
    }

    /** Pesquisa, responde e continua ouvindo enquanto a pessoa quiser saber mais do assunto. */
    private fun research(conversation: List<Research.Message>) {
        val key = KeyVault(this).read()
            ?: return say("Para pesquisar, abra o app e siga os passos em Ajustes, Pesquisa e perguntas.", Status.Scene.TALK)
        Status.update { copy(stage = Status.Stage.SEARCHING) }
        speaker.speak("Um instante.", WAIT_ID)
        val current = turn
        val live = LiveAnswer()
        val asked = SystemClock.elapsedRealtime()
        fun spent() = "${SystemClock.elapsedRealtime() - asked} ms"
        thread(name = "pesquisa") {
            val result = runCatching {
                Research(key, prefs).ask(conversation, LocalDate.now(), { step -> main.post { if (started && turn == current) Diary.add("${spent()}: $step") } }) { text ->
                    main.post {
                        if (!started || turn != current) return@post
                        if (!live.started) Diary.add("Primeira frase da pesquisa em ${spent()}")
                        live.show(text)
                    }
                }
            }
            main.post {
                if (!started || turn != current) return@post
                Status.update { copy(stage = Status.Stage.REPLYING) }
                result.onSuccess { answer ->
                    val way = prefs.researchWay?.let { it.model + if (it.search) " com busca" else "" }
                    Diary.add("Pesquisa completa em ${spent()}: ${answer.text.length} letras, ${answer.sources.size} fontes, $way")
                    live.finish(answer) {
                        hear { text, _ -> continueResearch(conversation + Research.Message(false, answer.text, answer.material), text) }
                    }
                }.onFailure {
                    Diary.problem("Pesquisa falhou", it)
                    val message = (it as? Research.Failure)?.message ?: "Não consegui pesquisar."
                    if (live.started) return@onFailure live.fail(message)
                    Status.update { copy(answer = null) }
                    say(message, Status.Scene.TALK)
                }
            }
        }
    }

    /** Uma resposta falada e mostrada enquanto ainda está chegando. */
    private inner class LiveAnswer {
        private var talk: Speaker.Talk? = null
        private var id = ""
        private var told = ""
        val started get() = talk != null

        /** [text] é tudo o que já chegou. */
        fun show(text: String) {
            if (!text.startsWith(told) || text == told) return
            // Sem as fontes, que só chegam no fim.
            Status.update { copy(answer = Research.Answer(text, fromAi = false), reply = text) }
            val now = talk ?: begin()
            now.add(Research.spoken(text.substring(told.length)))
            told = text
        }

        private fun begin(): Speaker.Talk {
            id = (++speech).toString()
            Status.update { copy(stage = Status.Stage.REPLYING, scene = Status.Scene.CAULDRON, sceneId = speech) }
            Diary.replied("(resposta da pesquisa)", id)
            return speaker.open(id).also { talk = it }
        }

        fun finish(answer: Research.Answer, then: () -> Unit) {
            Status.update { copy(answer = answer) }
            if (!started) return say(Research.spoken(answer.text), then = then)
            Status.update { copy(reply = answer.text) }
            end(if (answer.text.startsWith(told)) answer.text.substring(told.length) else "", answer.text.length, then)
        }

        fun fail(message: String) = end(message, told.length + message.length, ::finishTurn)

        private fun end(rest: String, length: Int, then: () -> Unit) {
            afterSpeech = then
            val text = Research.spoken(rest)
            if (text.isNotEmpty()) talk?.add(text)
            talk?.end()
            giveUpAfter(id, length)
        }
    }

    private fun goodbye(text: String) {
        if (!CommandParser.thanks(text)) return finishTurn()
        Status.update { copy(stage = Status.Stage.REPLYING, heard = text) }
        say("De nada.", Status.Scene.TALK)
    }

    private fun continueResearch(conversation: List<Research.Message>, text: String?) {
        if (text == null) return finishTurn()
        if (CommandParser.endsConversation(text)) return goodbye(text)
        val command = understand(text)
        // Aqui "sim", "quero" ou uma palavra solta respondem à pergunta que ele acabou de fazer.
        if (command is Command.Unknown && Ask.refuses(text)) return say(CANNOT, Status.Scene.TALK)
        when (command) {
            is Command.Search, is Command.Unknown, is Command.Doubt, Command.Topic, Command.Greeting -> {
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
                is NoteOrder.Edit -> edit(order, asked)
                is NoteOrder.Read -> read(order, asked)
                NoteOrder.Titles -> {
                    val all = notes.all()
                    remember(asked, "Disse os títulos das notas")
                    if (all.isEmpty()) return say("Seu bloco de notas está vazio.", Status.Scene.TALK)
                    val text = "Você tem ${Notes.count(all.size)}:\n" + all.joinToString("\n") { it.name.trimEnd('.') + "." }
                    Status.update { copy(answer = Research.Answer(text, fromAi = false)) }
                    say(text)
                }
                is NoteOrder.Open -> {
                    if (!openable()) return
                    val note = order.note?.let { pick(it, asked) ?: return }
                    remember(asked, "Abriu o bloco de notas")
                    say(if (note == null) "Abrindo suas notas." else "Abrindo a ${note.called}.", Status.Scene.TALK) {
                        MainActivity.openNotes(this, note?.id)
                        finishTurn()
                    }
                }
                is NoteOrder.Erase -> erase(order, asked)
                is NoteOrder.ReadAt -> {
                    val note = order.note?.let { pick(it, asked) ?: return }
                    readAt(note, order.at, asked)
                }
                is NoteOrder.StopReading -> stopReading(order, asked)
                NoteOrder.Unclear -> say("Não entendi o que fazer com essa nota. Diga, por exemplo: adicione, remova ou leia.", Status.Scene.TALK) {
                    hear { text, error -> if (text == null) finishTurn() else answer(text, error) }
                }
                NoteOrder.WhenRead -> {
                    val all = recitals.all().sortedBy { it.next }
                    say(if (all.isEmpty()) "Nenhuma leitura marcada." else all.joinToString(" ") { "${it.title(notes).trimEnd('.')}, ${it.repeats()}." })
                }
            }
        }.onFailure(::notesFailed)
    }

    private fun notesFailed(error: Throwable) {
        Diary.problem("Falha no bloco de notas", error)
        say("Não consegui usar o bloco de notas.", Status.Scene.TALK)
    }

    /** A nota que a pessoa disse. Se não houver uma só, responde e devolve nulo. */
    private fun pick(said: String, asked: String): Note? {
        val found = notes.find(said)
        if (found.size == 1) return found[0]
        if (found.isEmpty()) {
            // "A lista de presidentes do Brasil" não é uma nota da pessoa, e sim uma pergunta.
            val other = CommandParser.parse(asked, notes = false)
            if (other is Command.Search && (!locked() || prefs.answerLocked)) {
                remember(asked, summary(other))
                research(listOf(Research.Message(true, other.question)))
                return null
            }
        }
        val some = found.ifEmpty { notes.all() }
        val names = some.take(4).joinToString("; ") { it.name.trimEnd('.') }
        say(
            when {
                some.isEmpty() -> "Seu bloco de notas está vazio."
                found.isEmpty() && locked() -> "Não encontrei essa nota."
                found.isEmpty() -> "Não encontrei a nota $said. Você tem: $names."
                else -> "Encontrei ${found.size}: $names. Peça de novo, dizendo o título."
            },
            Status.Scene.TALK,
        )
        return null
    }

    private fun write(order: NoteOrder.Write, asked: String) {
        val title = order.note
        val old = if (title == NoteParser.RECENT) listOfNotNull(notes.all().firstOrNull { it.list }) else title?.let { notes.titled(it) }.orEmpty().let { all ->
            // "Na lista", sem dizer qual: a mudada por último.
            if (title != null && !order.new && Note.isList(title) && Notes.key(title).isEmpty()) all.take(1) else all
        }
        if (title == NoteParser.RECENT && old.isEmpty()) return say("Você ainda não tem listas. Para começar uma, diga: crie uma lista.", Status.Scene.TALK)
        val list = order.list || title != null && Note.isList(title)
        // "Crie uma lista de compras" não mexe em uma nota de texto com o mesmo título.
        val same = old.filter { Notes.key(it.title) == Notes.key(title!!) && (!order.new || it.list == list) }
        // Criar com um título que já existe continua a mesma nota, para não ficarem duas iguais.
        val note = if (order.new) same.firstOrNull() else old.singleOrNull() ?: same.firstOrNull()
        if (note == null && old.size > 1 && !order.new) {
            return say("Encontrei ${old.size} notas parecidas. Peça de novo, dizendo o título inteiro.", Status.Scene.TALK)
        }
        if (title == NoteParser.LAST && note == null) return say("Seu bloco de notas está vazio.", Status.Scene.TALK)
        val text = order.text
        if (text == null) {
            remember(asked, "Anotou um ditado")
            return if (note == null && title == null) askTitle(list) else begin(title.orEmpty(), note, note?.list ?: list, order.new)
        }
        val name = note?.title ?: title.orEmpty()
        val steps = if (note?.list ?: list) NoteParser.steps(text) else emptyList()
        if (steps.any { it.drop }) {
            return correct(note, name, steps, asked, show = order.new)
        }
        val lines = if (note?.list ?: list) NoteParser.items(text) else listOf(text)
        val saved = if (note != null) notes.append(note, lines) else notes.put(name, lines.joinToString("\n"), list = list)
        if (order.new) showNote(saved)
        remember(asked, "Anotou")
        Status.update { copy(board = listOf(saved.title.ifEmpty { "Anotado" }) + lines.take(2)) }
        val where = if (saved.title.isEmpty()) "" else if (note == null) " em uma ${if (list) "lista" else "nota"} nova, ${saved.title}" else " na ${saved.called}"
        say("Anotei$where: ${lines.joinToString(", ").trimEnd('.')}.", Status.Scene.BOARD)
    }

    /** Faz os passos na lista [note], ou em uma nova com o título [name], e conta como ela ficou. */
    private fun correct(note: Note?, name: String, steps: List<NoteParser.Step>, asked: String, show: Boolean = false) {
        val done = NoteEdit.apply(note ?: Note(0, name, "", 0, list = true), steps, locked = locked())
        val saved = if (note != null) notes.put(note.title, done.body, note.id) else notes.put(name, done.body, list = true)
        if (show) showNote(saved)
        remember(asked, "Anotou e corrigiu")
        val put = saved.lines.takeLast(done.recent)
        val what = if (put.isEmpty()) "" else "Anotei na ${saved.called}: ${put.joinToString(", ").trimEnd('.')}. "
        say(what + done.copy(added = 0, left = null).tell(), Status.Scene.TALK)
    }

    private fun edit(order: NoteOrder.Edit, asked: String) {
        val found = if (order.note == NoteParser.RECENT) notes.all().filter { it.list }.take(1) else notes.titled(order.note)
        val note = found.singleOrNull() ?: return say(
            if (found.isEmpty() && order.note != NoteParser.RECENT) "Não encontrei a ${order.note}." else if (found.isEmpty()) "Você ainda não tem listas. Para começar uma, diga: crie uma lista." else "Encontrei ${found.size} listas parecidas. Peça de novo, dizendo o título inteiro.",
            Status.Scene.TALK,
        )
        if (order.steps.any { !it.drop || it.text.isNotEmpty() }) return correct(note, note.title, order.steps, asked)
        if (locked()) return say("Desbloqueie o celular para isso.", Status.Scene.TALK)
        say("O que devo remover da ${note.called}?", Status.Scene.TALK) {
            hear { text, _ ->
                Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                val steps = text?.let(NoteParser::steps).orEmpty()
                when {
                    locked() -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                    text == null || NoteParser.endsDictation(text) || NoteParser.refuses(text) -> say("Tudo bem, não apaguei.", Status.Scene.TALK)
                    else -> runCatching { correct(note, note.title, if (steps.any { it.drop }) steps else listOf(NoteParser.Step(true, text)), asked) }.onFailure(::notesFailed)
                }
            }
        }
    }

    /** Mostra na tela a nota que está sendo escrita, se o celular estiver desbloqueado. */
    private fun showNote(note: Note) {
        if (!locked() && ClockControl.canOpenApps(this)) MainActivity.openNotes(this, note.id)
    }

    /** Começa um ditado. A nota com título já nasce antes, para aparecer na tela enquanto a pessoa fala. */
    private fun begin(title: String, old: Note?, list: Boolean, new: Boolean) {
        val note = old ?: if (title.isEmpty()) null else notes.put(title, "", list = list)
        Notes.dictating = note?.id
        note?.let(::showNote)
        val known = if (new && old != null) "Essa ${if (list) "lista" else "nota"} já existe, vou continuar nela. " else ""
        val how = if (list) "Pode dizer os itens." else "Pode ditar o texto."
        dictate(title, note, "$known$how Quando acabar, diga pronto.", list, fresh = old == null)
    }

    private fun askTitle(list: Boolean, again: Boolean = false): Unit = say(
        (if (again) "Não entendi. " else "") + if (list) "Qual é o nome da lista?" else "Qual é o título?", Status.Scene.TALK,
    ) {
        hear(free = true) { text, _ ->
            Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
            val title = if (text == null) "" else NoteParser.title(text)
            when {
                locked() && !prefs.writeNotesLocked -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                text == null && !again -> askTitle(list, again = true)
                title == null -> say("Tudo bem, não anotei nada.", Status.Scene.TALK)
                else -> runCatching {
                    val kind = list || Note.isList(title)
                    val old = notes.all().firstOrNull { title.isNotEmpty() && it.title.isNotEmpty() && it.list == kind && Notes.key(it.title) == Notes.key(title) }
                    begin(title, old, kind, new = true)
                }.onFailure(::notesFailed)
            }
        }
    }

    /**
     * Cada fala é gravada na hora, até a pessoa dizer "pronto" ou se calar. Em uma lista ela vira itens; em um texto, a frase seguinte.
     * Com [fresh], a nota nasceu neste ditado.
     */
    private fun dictate(
        title: String, note: Note?, prompt: String, list: Boolean, count: Int = 0, silent: Boolean = false, before: Note? = null, fresh: Boolean = false, recent: Int = 0, dropping: Boolean = false,
    ): Unit = say(prompt, Status.Scene.TALK) {
        hear(NoteParser::surelyEnds, dictation = true) { text, error ->
            Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
            Notes.dictating = note?.id
            val steps = if (!list || text == null) emptyList() else NoteParser.dictated(note?.let { notes.get(it.id) }, text, notes.all().map { it.title })
                .let { all -> if (dropping && all.none { it.drop }) listOf(NoteParser.Step(true, text)) else all }
            when {
                locked() && !prefs.writeNotesLocked -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                text == null && !silent -> dictate(title, note, "${Transcriber.explain(error)} Pode repetir.", list, count, silent = true, before, fresh, recent, dropping)
                text != null && count > 0 && note != null && NoteParser.undoes(text) -> runCatching {
                    if (before == null) return@runCatching dictate(title, note, "Só consigo apagar ${if (list) "o último item" else "a última frase"}. O que mais?", list, count, fresh = fresh, recent = recent)
                    val now = notes.get(note.id) ?: note
                    val rest = (recent - (now.lines.size - before.lines.size)).coerceIn(0, before.lines.size)
                    dictate(title, notes.put(note.title, before.body, note.id), "${if (now.lines.size < before.lines.size) "Coloquei de volta" else "Apaguei"}. O que mais?", list, count, fresh = fresh, recent = rest)
                }.onFailure(::notesFailed)
                text == null || NoteParser.endsDictation(text) -> runCatching {
                    // Só o título também vale: a nota fica pronta para completar depois.
                    val saved = note?.let { notes.get(it.id) }
                    say(
                        when {
                            saved == null -> "Tudo bem, não anotei nada."
                            count > 0 -> "Pronto. Guardei a ${saved.called}."
                            fresh -> "Pronto. Criei a ${saved.called}, ainda ${if (list) "sem itens" else "sem texto"}."
                            else -> "Tudo bem, a ${saved.called} ficou como estava."
                        },
                        Status.Scene.TALK,
                    )
                }.onFailure(::notesFailed)
                dropping && NoteParser.refuses(text) -> dictate(title, note, "Tudo bem. O que mais?", list, count, before = before, fresh = fresh, recent = recent)
                // Só "remova": pergunta o quê, e a próxima fala é o que sai.
                steps == listOf(NoteParser.Step(true, "")) -> dictate(title, note, "O que devo remover?", list, count, before = before, fresh = fresh, recent = recent, dropping = true)
                steps.any { it.drop } -> runCatching {
                    val now = note?.let { checkNotNull(notes.get(it.id)) { "a nota sumiu" } }
                    val done = NoteEdit.apply(now ?: Note(0, title, "", 0, list = true), steps, recent, locked())
                    val saved = if (now != null) notes.put(now.title, done.body, now.id) else notes.put(title, done.body, list = true).also(::showNote)
                    val changed = done.added > 0 || done.gone.isNotEmpty()
                    val last = if (changed) now ?: saved.copy(body = "") else before
                    dictate(title, saved, "${done.tell()} O que mais?", list, if (changed) maxOf(count + done.added, 1) else count, before = last, fresh = fresh, recent = done.recent)
                }.onFailure(::notesFailed)
                else -> runCatching {
                    val lines = if (list) NoteParser.items(text) else listOfNotNull(NoteParser.tidy(text))
                    val old = note?.let { notes.get(it.id) }
                    val saved = when {
                        old == null -> notes.put(title, lines.joinToString("\n"), list = list).also { if (note == null) showNote(it) }
                        // As frases de um mesmo ditado seguem no mesmo parágrafo.
                        !list && count > 0 && lines.isNotEmpty() -> notes.extend(old, lines[0])
                        else -> notes.append(old, lines)
                    }
                    dictate(title, saved, "Anotei. O que mais?", list, count + lines.size, before = old ?: saved.copy(body = ""), fresh = fresh, recent = recent + lines.size)
                }.onFailure(::notesFailed)
            }
        }
    }

    private fun read(order: NoteOrder.Read, asked: String) {
        val items = if (order.note == null) notes.all() else listOf(pick(order.note, asked) ?: return)
        remember(asked, "Leu o bloco de notas")
        if (order.open && openable().not()) return
        if (order.open) MainActivity.openNotes(this, if (order.note == null) null else items[0].id)
        if (items.isEmpty()) return say("Seu bloco de notas está vazio.", Status.Scene.TALK)
        val text = Notes.describe(items)
        Status.update { copy(answer = Research.Answer(text, fromAi = false)) }
        say(text)
    }

    private fun readAt(note: Note?, at: ClockOrder.Alarm, asked: String, tries: Int = 0) {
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
                            readAt(note, if (text == null) at else ClockParser.complete(at, text, LocalDateTime.now()), asked, tries + 1)
                        }.onFailure(::notesFailed)
                    }
                }
            }
        }
        val now = LocalDateTime.now()
        val new = recitals.add(note?.id, time, at.days, at.date, now) ?: return say("Esse horário já passou.", Status.Scene.TALK)
        RecitalReceiver.check(this)
        remember(asked, "Marcou hora para ler as notas")
        Status.update { copy(board = listOf(new.title(notes), new.repeats(), "ler em voz alta")) }
        val first = if (at.days.isEmpty()) "" else " A primeira vez é ${ClockTalk.moment(new.next, now)}."
        val empty = (if (note == null) notes.all() else listOf(note)).none { it.lines.isNotEmpty() }
        val warn = if (empty) " Por enquanto não há texto aí. Se continuar assim, fico quieto." else ""
        val what = if (note == null) "suas notas" else "a ${note.called}"
        say("Combinado. Vou ler $what ${new.repeats()}, mesmo com a tela bloqueada.$first$warn", Status.Scene.BOARD)
    }

    private fun stopReading(order: NoteOrder.StopReading, asked: String) {
        val note = order.note?.let { pick(it, asked) ?: return }
        val scope = if (note == null) recitals.all() else recitals.of(note.id)
        // "Das 7" pode ser das 19.
        val found = if (order.time == null) scope else scope.filter { it.time == order.time }
            .ifEmpty { scope.filter { it.time.hour % 12 == order.time.hour % 12 && it.time.minute == order.time.minute } }
        if (found.isEmpty()) return say("Não encontrei essa leitura marcada.", Status.Scene.TALK)
        recitals.remove(found)
        RecitalReceiver.check(this)
        remember(asked, "Desmarcou a leitura das notas")
        val which = found.joinToString("; ") { "${it.title(notes).trimEnd('.')}, ${it.repeats()}" }
        say("Pronto. Não vou mais ler: $which. As notas continuam guardadas.", Status.Scene.TALK)
    }

    private fun erase(order: NoteOrder.Erase, asked: String) {
        if (order.all) {
            val all = notes.all()
            if (all.isEmpty()) return say("Seu bloco de notas já está vazio.", Status.Scene.TALK)
            return confirmErase("Isso apaga ${if (all.size == 1) "a sua única nota" else "todas as suas ${all.size} notas"}. Posso apagar?", asked, "Apagou ${Notes.count(all.size)}") {
                notes.remove(all)
            }
        }
        val said = order.text
        if (order.note == null && said != null) return eraseAnywhere(said, asked)
        val note = pick(order.note ?: NoteParser.HERE, asked) ?: return
        when {
            order.clear && note.lines.isEmpty() -> say("A ${note.called} já está ${if (note.list) "sem itens" else "sem texto"}.", Status.Scene.TALK)
            order.clear -> confirmErase("Isso apaga ${if (note.list) "todos os itens" else "todo o texto"} da ${note.called}. Posso apagar?", asked, "Limpou uma nota") { rewrite(note, "") }
            order.line != null -> {
                val (line, left) = NoteEdit.line(note, order.line)
                    ?: return say("A ${note.called} não tem ${if (note.list) "esse item" else "essa frase"}.", Status.Scene.TALK)
                confirmErase("${line.trimEnd('.')}, da ${note.called}. Posso apagar?", asked, "Apagou uma linha de uma nota") { rewrite(note, left) }
            }
            said == null -> confirmErase("Vou apagar a ${note.called}, inteira. Posso?", asked, "Apagou uma nota") { notes.remove(listOf(note)) }
            else -> {
                val spots = spots(listOf(note), said)
                // "Da nota" pode ser outra, se nenhuma estiver aberta na tela.
                if (spots.isEmpty() && order.note == NoteParser.HERE && Notes.open == null) return eraseAnywhere(said, asked)
                if (spots.isNotEmpty()) return eraseSpots(spots, said, asked)
                val some = note.lines.take(3).joinToString("; ") { it.trimEnd('.') }
                say("Não encontrei $said na ${note.called}. " + if (some.isEmpty()) "Ela está ${if (note.list) "sem itens" else "sem texto"}." else "Nela está escrito: $some.", Status.Scene.TALK)
            }
        }
    }

    /** O que foi dito ou, em "leite e ovos", cada parte. Cada lista interna são os lugares possíveis de uma parte. */
    private fun spots(where: List<Note>, said: String): List<List<NoteEdit.Spot>> {
        val whole = where.flatMap { NoteEdit.find(it, said) }
        if (whole.isNotEmpty()) return listOf(whole)
        val each = pieces(where, said)
        if (each.size < 2) return emptyList()
        return each.map { one -> where.flatMap { NoteEdit.find(it, one) } }.takeIf { all -> all.none { it.isEmpty() } }.orEmpty()
    }

    private fun pieces(where: List<Note>, said: String) = where.filter { it.list }.firstNotNullOfOrNull { note -> NoteEdit.items(note, said).ifEmpty { null } } ?: NoteParser.items(said)

    /** "Apague o leite", sem dizer de qual nota. */
    private fun eraseAnywhere(said: String, asked: String) {
        val all = notes.all()
        val titled = all.filter { it.title.isNotEmpty() && Notes.key(it.title) == Notes.key(said) }
        val spots = if (titled.size == 1) emptyList() else spots(listOfNotNull(Notes.open?.let(notes::get)), said).ifEmpty { spots(all, said) }
        if (spots.isNotEmpty()) return eraseSpots(spots, said, asked)
        val note = titled.singleOrNull() ?: notes.find(said).singleOrNull()
            ?: return say("Não encontrei $said nas suas notas. Diga, por exemplo: apague leite da nota compras.", Status.Scene.TALK)
        confirmErase("Vou apagar a ${note.called}, inteira. Posso?", asked, "Apagou uma nota") { notes.remove(listOf(note)) }
    }

    private fun eraseSpots(spots: List<List<NoteEdit.Spot>>, said: String, asked: String) {
        spots.firstOrNull { it.size > 1 }?.let { many ->
            val names = many.take(3).joinToString("; ") { "${it.partText}, na ${it.note.called}" }
            return say("Encontrei ${many.size}: $names. Peça de novo, dizendo mais palavras ou o título da nota.", Status.Scene.TALK)
        }
        val found = spots.map { it[0] }
        val one = found.singleOrNull()
        if (one != null && !one.sure) return askHowMuch(one, asked)
        val names = found.joinToString(" e ") { it.partText }
        confirmErase("$names, da ${found[0].note.called}. Posso apagar?", asked, "Apagou parte de uma nota") {
            if (one != null) return@confirmErase rewrite(one.note, NoteEdit.without(one, one.part))
            // Procura cada parte de novo, porque a anterior já mudou o texto.
            found.forEach { spot ->
                val now = checkNotNull(notes.get(spot.note.id)) { "a nota sumiu" }
                val at = NoteEdit.find(now, spot.exactText).first()
                rewrite(now, NoteEdit.without(at, at.part))
            }
        }
    }

    /** O que foi dito está no meio de uma frase: apaga só isso ou ela toda? */
    private fun askHowMuch(spot: NoteEdit.Spot, asked: String, again: Boolean = false): Unit =
        say("${if (again) "Não entendi. " else ""}Na ${spot.note.called} está escrito: ${spot.partText}. Apago só ${spot.exactText} ou a frase inteira?", Status.Scene.TALK) {
            hear { text, _ ->
                Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                val whole = text?.let { NoteParser.wantsWhole(it, spot.exactText) }
                when {
                    locked() -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                    text != null && NoteParser.refuses(text) -> say("Tudo bem, não apaguei.", Status.Scene.TALK)
                    whole == null && !again -> askHowMuch(spot, asked, again = true)
                    whole == null -> say("Tudo bem, não apaguei.", Status.Scene.TALK)
                    else -> runCatching {
                        rewrite(spot.note, NoteEdit.without(spot, if (whole) spot.part else spot.exact))
                        remember(asked, "Apagou parte de uma nota")
                        say("Pronto, apaguei ${if (whole) "a frase" else spot.exactText}.", Status.Scene.TALK)
                    }.onFailure(::notesFailed)
                }
            }
        }

    /** Troca o texto, se a nota não mudou desde que a pessoa pediu. */
    private fun rewrite(note: Note, body: String) {
        val now = checkNotNull(notes.get(note.id)) { "a nota sumiu" }
        check(now.body == note.body) { "a nota mudou" }
        notes.put(now.title, body, now.id)
    }

    private fun confirmErase(question: String, asked: String, did: String, again: Boolean = false, act: () -> Unit): Unit = say(question, Status.Scene.TALK) {
        hear(CommandParser::answers) { text, _ ->
            Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
            when {
                locked() -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                text != null && NoteParser.confirmsErase(text) == true -> runCatching {
                    act()
                    RecitalReceiver.check(this)
                    remember(asked, did)
                    say("Pronto, apaguei.", Status.Scene.TALK)
                }.onFailure(::notesFailed)
                !again && (text == null || NoteParser.confirmsErase(text) == null) -> confirmErase("Não entendi. $question", asked, did, again = true, act)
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
                hear(free = true) { text, _ ->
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
                    .onFailure { Diary.problem("Falha ao marcar", it) }.getOrDefault(false)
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
            Diary.problem("Falha ao ler a agenda", it)
            remember(asked, "Não conseguiu abrir a agenda")
            return say("Não consegui abrir a agenda.", Status.Scene.TALK)
        }
        when (step) {
            is ChangeDialog.Turn.Ask -> say(step.text, Status.Scene.TALK) {
                hear(free = true) { text, _ ->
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
        val ok = runCatching(change).onFailure { Diary.problem("Falha ao mudar a agenda", it) }.getOrDefault(false)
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
            is ClockOrder.ChangeAlarm -> changeAlarm(order)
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

    /** O Android não deixa editar um alarme: marca o novo e depois cancela o antigo, para nunca ficar sem nenhum. */
    private fun changeAlarm(order: ClockOrder.ChangeAlarm, asked: Int = 0) {
        val now = LocalDateTime.now()
        val next = clock.next()
        // "Das 7" pode ser das 19. Só o próximo a tocar pode ser cancelado daqui.
        val same = next != null && (order.old == null || order.old == next.toLocalTime() || order.old.plusHours(12) == next.toLocalTime())
        val new = (if (same) next!!.toLocalTime() else order.old)?.let(order::near) ?: order.new
        val first = new.first(now)
        if (first == null) {
            if (asked > 1) return say("Não entendi a hora, então não mudei.", Status.Scene.TALK)
            return say(if (asked == 0) "Para que horas?" else "Não entendi. Para que horas?", Status.Scene.TALK) {
                hear { text, _ ->
                    Status.update { copy(stage = Status.Stage.REPLYING, heard = text ?: heard) }
                    when {
                        locked() -> say("Desbloqueie o celular para isso.", Status.Scene.TALK)
                        text != null && (AppointmentParser.confirmation(text) == false || CommandParser.endsConversation(text)) -> say("Tudo bem, não mudei.", Status.Scene.TALK)
                        else -> changeAlarm(if (text == null) order else order.copy(new = ClockParser.complete(order.new, text, LocalDateTime.now()), loose = ClockParser.loose(text, LocalDateTime.now())), asked + 1)
                    }
                }
            }
        }
        // Sem nada para mudar, "ajuste o alarme para as 7" é marcar um.
        if (next == null || new.date != null && new.date != first.toLocalDate()) return alarm(new)
        if (!openable()) return
        if (next == first) return say("O próximo alarme já é ${ClockTalk.moment(first, now)}.", Status.Scene.TALK)
        if (!clock.set(new)) return say("Não consegui falar com o relógio deste celular.", Status.Scene.TALK)
        val moment = ClockTalk.moment(first, now)
        fun pick() = say("Marquei o novo para $moment. Abri o relógio para você desligar o antigo.", Status.Scene.TALK) {
            clock.showAlarms()
            finishTurn()
        }
        main.postDelayed({
            if (!same || !clock.dismiss(next)) return@postDelayed pick()
            // Se o novo toca antes, não dá para saber se o antigo saiu.
            await({ clock.next().let { it != null && it != next && it <= first } && first > next }) { sure ->
                if (sure) say("Alarme mudado para $moment. O de ${ClockTalk.moment(next, now)} não vai tocar.", Status.Scene.TALK) else pick()
            }
        }, 800)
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
        Command.Topic, is Command.Doubt -> "Perguntou se era uma pesquisa"
        Command.Greeting -> "Cumprimentou"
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
        spotify.prepare(order, otherSongs())
        say(if (unlock) "Desbloqueie e eu toco $name." else "Procurando $name.", Status.Scene.TALK) { search(order) }
    }

    private fun otherSongs() = transcriber.others.mapNotNull { CommandParser.parse(it) as? Command.Play }

    private fun search(order: Command.Play) {
        audio.abandonAudioFocusRequest(focus)
        spotify.play(order, otherSongs()) { result ->
            Status.update { copy(music = spotify.report) }
            Diary.detail(spotify.report)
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

    /** Fala e mostra [text]. A voz não espera a animação. */
    private fun say(text: String, scene: Status.Scene = Status.Scene.CAULDRON, then: () -> Unit = ::finishTurn) {
        val id = (++speech).toString()
        Status.update { copy(reply = text, scene = scene, sceneId = speech) }
        afterSpeech = then
        Diary.replied(text, id)
        speaker.speak(text, id, loud = reciting)
        giveUpAfter(id, text.length)
    }

    /** Se a voz travar, a conversa segue. */
    private fun giveUpAfter(id: String, length: Int) {
        main.postDelayed({
            if (id == speech.toString() && afterSpeech != null) {
                Diary.add("A voz travou e foi parada")
                speaker.stop()
            }
            spoken(id)
        }, SPEECH_TIMEOUT_MS + (length * 100L / prefs.speed).toLong())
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
        Notes.dictating = null
        Diary.end()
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
        cues.release()
        unregisterReceiver(unplugged)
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
                    if (listen()) main.post { if (active && started) talk("Ouviu o nome") }
                } catch (e: Exception) {
                    Diary.problem("Falha na escuta", e)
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
        private const val CANNOT = "Isso eu ainda não sei fazer."
        private const val WAIT_ID = "espera"
        private const val CONFIRM_MS = 3_000L
        private const val RETRY_MS = 3_000L
        private const val MAX_CALLED = 3

        fun start(context: Context) = launch(context, null)

        fun talk(context: Context) = launch(context, ACTION_TALK)

        fun reciting(context: Context, notes: List<Long?>): Intent = Intent(context, VoiceService::class.java).setAction(ACTION_RECITE)
            .putExtra(LISTS, notes.map { it?.toString() ?: ALL }.toTypedArray())

        /** Falso se o Android não deixar ligar o serviço agora. */
        fun recite(context: Context, notes: List<Long?>) = runCatching { context.startForegroundService(reciting(context, notes)) }
            .onFailure { Diary.problem("Leitura não iniciada", it) }.isSuccess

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
                Diary.problem("Serviço não iniciado", e)
                Status.update { copy(error = "O Android não deixou iniciar a escuta. Abra o app e toque em Ligar.") }
            }
        }
    }
}
