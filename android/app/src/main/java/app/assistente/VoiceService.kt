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
import android.media.AudioAttributes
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
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

/** Escuta a palavra de ativação e conduz a conversa: ouvir, entender, agir e responder. */
class VoiceService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var music: MusicController
    private lateinit var agenda: Agenda
    private lateinit var transcriber: Transcriber
    private lateinit var tts: TextToSpeech
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var focus: AudioFocusRequest
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }

    private var started = false
    private var ttsReady = false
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
        agenda = Agenda(this)
        transcriber = Transcriber(this)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "assistente:escuta")
        val speech = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speech).build()
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS &&
                tts.setLanguage(Locale.forLanguageTag("pt-BR")) >= TextToSpeech.LANG_AVAILABLE
            if (ttsReady) tts.setAudioAttributes(speech) else Status.update { copy(error = "Sem voz em português") }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                val delay = SystemClock.elapsedRealtime() - wakeAt
                Status.update { if (replyMs == 0L && id != WAIT_ID) copy(replyMs = delay) else this }
            }

            override fun onDone(id: String?) = spoken(id)

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(id: String?) = spoken(id)

            override fun onError(id: String?, code: Int) = spoken(id)
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started && !begin()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when {
            intent?.action == ACTION_TALK -> talk()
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
        started = true
        @Suppress("WakelockTimeout") // A escuta é contínua; o usuário desliga pelo app.
        wakeLock.acquire()
        Status.update { copy(stage = Status.Stage.WAITING, error = null) }
        return true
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

    private fun waitForWakeWord() {
        talking = false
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
        Status.update {
            copy(stage = Status.Stage.LISTENING, heard = null, reply = null, answer = null, heardMs = 0, replyMs = 0, error = null)
        }
        if (locked()) LockActivity.show(this)
        hear(::answer)
    }

    private fun interrupt() {
        turn++
        speech++
        afterSpeech = null
        tts.stop()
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
                error = if (error == 0) null else "Transcrição falhou (código $error)",
            )
        }
        if (text == null) return say("Não entendi.", Status.Scene.TALK)
        val command = CommandParser.parse(text)
        if (locked() && !allowedLocked(command)) {
            remember(text, "Pediu para desbloquear")
            return say("Desbloqueie o celular para isso.", Status.Scene.TALK)
        }
        if (command is Command.Schedule) return schedule(command.draft, text)
        if (command != Command.Cancel) remember(text, summary(command))
        when (command) {
            is Command.Play -> play(command.query)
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
            is Command.Schedule -> Unit
            is Command.Unknown -> say("Ainda não sei fazer isso. Se for uma pesquisa, comece com: pesquise.", Status.Scene.TALK)
        }
    }

    private fun locked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun allowedLocked(command: Command) = when (command) {
        Command.Cancel -> true
        is Command.Schedule -> prefs.scheduleLocked
        is Command.ReadDay, Command.NextAppointment -> prefs.readAgendaLocked
        else -> prefs.answerLocked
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
            ?: return say("Para pesquisar, abra o app e siga os passos em Ajustes, Pesquisa na internet.", Status.Scene.TALK)
        Status.update { copy(stage = Status.Stage.SEARCHING) }
        if (ttsReady) tts.speak("Um instante.", TextToSpeech.QUEUE_FLUSH, null, WAIT_ID)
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
                val saved = runCatching { agenda.add(step.title, step.start, step.end) }
                    .onFailure { Log.e(TAG, "Falha ao marcar", it) }.getOrDefault(false)
                val moment = step.start.format(DateTimeFormatter.ofPattern("d/M 'às' H:mm"))
                remember(asked, if (saved) "Marcou: ${step.title}, $moment" else "Não conseguiu marcar")
                if (!saved) return say("Não consegui marcar. Confira no Google Agenda.", Status.Scene.TALK)
                Status.update { copy(board = Say.board(step.title, step.start)) }
                say(step.text, Status.Scene.BOARD)
            }
        }
    }

    private fun summary(command: Command) = when (command) {
        is Command.Play -> "Pedido enviado ao Spotify"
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
        is Command.Schedule -> "Marcou um compromisso"
        is Command.Search -> "Pesquisou na internet"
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

    private fun play(query: String) = say("Tocando $query.") {
        audio.abandonAudioFocusRequest(focus)
        when (music.play(query)) {
            MusicController.PlayResult.SESSION -> Status.update { copy(music = "Busca enviada ao Spotify: $query") }
            MusicController.PlayResult.APP_OPENED -> Status.update { copy(music = "Spotify aberto com a busca: $query") }
            MusicController.PlayResult.NOT_INSTALLED -> Status.update { copy(music = "Não consegui abrir o Spotify") }
        }
        finishTurn()
        main.postDelayed({
            if (started && music.hasAccess()) {
                val playing = music.nowPlaying() ?: "nada tocando"
                Status.update { copy(music = "Após 6 s: $playing (pedido: $query)") }
            }
        }, 6_000)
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
        if (!ttsReady || tts.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            return spoken(id)
        }
        main.postDelayed({ spoken(id) }, SPEECH_TIMEOUT_MS + text.length * 100L)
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
        waitForWakeWord()
    }

    override fun onDestroy() {
        started = false
        main.removeCallbacksAndMessages(null)
        detection?.stop()
        transcriber.stop()
        tts.shutdown()
        tone.release()
        audio.abandonAudioFocusRequest(focus)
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
            .setContentTitle("${prefs.name} está ouvindo")
            .setContentText("Diga “Hey Jarvis”")
            .setContentIntent(open)
            .setOngoing(true)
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

        private fun detector() = WakeWordDetector(
            asset("melspectrogram.onnx"), asset("embedding_model.onnx"), asset("hey_jarvis_v0.1.onnx"),
        )

        private fun asset(name: String) = assets.open(name).use { it.readBytes() }
    }

    companion object {
        private const val TAG = "Assistente"
        private const val CHANNEL = "escuta"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TALK = "app.assistente.TALK"
        private const val SPEECH_TIMEOUT_MS = 20_000L
        private const val WAIT_ID = "espera"
        private const val RETRY_MS = 3_000L

        fun start(context: Context) = launch(context, null)

        fun talk(context: Context) = launch(context, ACTION_TALK)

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
