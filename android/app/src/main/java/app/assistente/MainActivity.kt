package app.assistente

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.TimePickerDialog
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Telas do app: primeiro uso, Início, Hoje, Histórico, Ajustes e, dentro dele, Testes. */
class MainActivity : Activity() {
    private enum class Screen { SETUP, HOME, TODAY, NOTES, NOTE, HISTORY, SETTINGS, TESTS, SCRIPT, REPORT }

    private class Step(
        val title: String, val text: String, val button: String, val icon: Int,
        val done: () -> Boolean, val ask: () -> Unit,
    )

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var music: MusicController
    private lateinit var history: History
    private lateinit var agenda: Agenda
    private lateinit var ui: Ui
    private var backdrop: Backdrop? = null
    private var voiceCardView: View? = null
    private var speaker: Speaker? = null
    private var lesson: AlertDialog? = null
    private var nameChanged: () -> Unit = {}
    private lateinit var steps: List<Step>
    private var screen = Screen.HOME
    private var resumed = false
    private var step = 0

    /** A nota aberta; nula enquanto uma nova não tem nada escrito. */
    private var noteId: Long? = null

    /** O tipo da nota aberta: lista de itens ou texto livre. */
    private var noteList = false

    /** Grava o que está sendo escrito na nota aberta. */
    private var keepNote: () -> Unit = {}
    private var update: () -> Unit = {}
    private var stage: StageView? = null
    private var paper: () -> View = { window.decorView }
    private var backCallback: OnBackInvokedCallback? = null

    private val tick = object : Runnable {
        override fun run() {
            update()
            main.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        music = MusicController(this)
        history = History(this)
        runCatching { RecitalReceiver.check(this) }
        agenda = Agenda(this)
        steps = listOf(
            Step(
                "Posso ouvir você?",
                "O microfone fica atento ao seu chamado. Essa escuta acontece só no celular.",
                "Permitir microfone", R.drawable.ic_mic, ::hasMicrophone, ::askPermissions,
            ),
            Step(
                "Funcionar com a tela bloqueada",
                "Em “App assistente digital”, escolha Assistente.",
                "Escolher assistente", R.drawable.ic_lock, ::isDefaultAssistant,
            ) { open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) },
            Step(
                "Ficar sempre pronto",
                "Sem o limite de bateria, o Android não desliga a escuta sozinho.",
                "Tirar limite", R.drawable.ic_bolt, ::ignoresBatteryLimits, ::askBattery,
            ),
            Step(
                "Cuidar da sua agenda",
                "Usa o Google Agenda deste celular para mostrar, marcar, remarcar e desmarcar compromissos. Nada muda sem você confirmar.",
                "Permitir agenda", R.drawable.ic_today, { agenda.hasAccess() },
            ) { requestPermissions(Agenda.PERMISSIONS, 2) },
            Step(
                "Controlar a música",
                "Serve para saber o que está tocando. Suas notificações não são lidas. Se aparecer " +
                    "“Configuração restrita”, abra os três pontinhos na página do app, em Configurações.",
                "Permitir controle", R.drawable.ic_music, { music.hasAccess() },
            ) { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
        )
        step = savedInstanceState?.getInt("step") ?: 0
        noteId = savedInstanceState?.getLong("note", 0)?.takeIf { it != 0L }
        noteList = savedInstanceState?.getBoolean("list") == true
        val saved = savedInstanceState?.getString("screen")?.let(Screen::valueOf)
        val asked = if (savedInstanceState == null) asked(intent) else null
        show(saved ?: asked ?: if (prefs.setupDone) Screen.HOME else Screen.SETUP)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        asked(intent)?.let(::show)
    }

    /** A tela que o pedido por voz quer abrir. */
    private fun asked(intent: Intent): Screen? {
        if (!prefs.setupDone || !intent.getBooleanExtra(NOTES, false)) return null
        val note = Notes(this).get(intent.getLongExtra(NOTE, 0)) ?: return Screen.NOTES
        // Grava a que estava aberta antes de trocar.
        keepNote()
        keepNote = {}
        noteId = note.id
        return Screen.NOTE
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("screen", screen.name)
        outState.putInt("step", step)
        outState.putBoolean("list", noteList)
        noteId?.let { outState.putLong("note", it) }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Status.home = screen == Screen.HOME
        main.post(tick)
    }

    override fun onPause() {
        resumed = false
        Status.home = false
        keepNote()
        Notes.open = null
        main.removeCallbacks(tick)
        speaker?.shutdown()
        speaker = null
        lesson?.dismiss()
        super.onPause()
    }

    /** Depois de duas recusas o Android para de perguntar; a saída é a página do app em Configurações. */
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val blocked = permissions.indices.any {
            results[it] != PackageManager.PERMISSION_GRANTED && permissions[it] in REQUIRED &&
                !shouldShowRequestPermissionRationale(permissions[it])
        }
        if (blocked) {
            toast("Toque em Permissões para liberar")
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun show(next: Screen) {
        keepNote()
        keepNote = {}
        Notes.open = null
        screen = next
        Status.home = resumed && next == Screen.HOME
        update = {}
        ui = Ui(this, prefs)
        backdrop = Backdrop.create(ui)
        val body = when (next) {
            Screen.SETUP -> setup()
            Screen.HOME -> home()
            Screen.TODAY -> today()
            Screen.NOTES -> notes()
            Screen.NOTE -> note()
            Screen.HISTORY -> history()
            Screen.SETTINGS -> settings()
            Screen.TESTS -> tests()
            Screen.SCRIPT -> script()
            Screen.REPORT -> report()
        }
        val root = ui.column().apply {
            background = backdrop ?: ColorDrawable(ui.skin.background)
            addView(body, ui.wide(0, 1f))
            if (next != Screen.SETUP) addView(tabs())
            setOnApplyWindowInsetsListener { view, insets ->
                val area = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout(),
                )
                view.setPadding(area.left, area.top, area.right, area.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        ui.tintBars(window)
        if (next == Screen.HOME) smokeOver()
        update()
        handleBack()
    }

    /** Voltar leva à tela anterior do app em vez de fechá-lo. */
    private fun handleBack() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        backCallback?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
        backCallback = null
        val target = when (screen) {
            Screen.HOME, Screen.SETUP -> return
            Screen.TESTS -> Screen.SETTINGS
            Screen.SCRIPT, Screen.REPORT -> Screen.TESTS
            Screen.NOTE -> Screen.NOTES
            else -> Screen.HOME
        }
        backCallback = OnBackInvokedCallback { show(target) }.also {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
        }
    }

    private fun tabs(): View = ui.row(4).apply {
        background = ui.shape(ui.skin.bar, 34)
        setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
        layoutParams = ui.wide().apply { setMargins(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(12)) }
        // Cinco abas com letra grande não cabem: todas diminuem juntas até a mais longa caber.
        val room = resources.displayMetrics.widthPixels / 5f - ui.dp(14)
        val widest = ui.text("Histórico", 13f, 700).run { paint.measureText(text.toString()) }
        val size = 13f * minOf(1f, room / widest)
        fun tab(target: Screen, label: String, icon: Int) {
            val on = screen == target || (screen in TESTING && target == Screen.SETTINGS) || (screen == Screen.NOTE && target == Screen.NOTES)
            val ink = if (on) ui.skin.onAccent else ui.skin.text
            val item = ui.column(2).apply {
                gravity = Gravity.CENTER
                background = ui.pressable(if (on) ui.accent else ui.skin.bar, 28)
                isSelected = on
                addView(
                    ImageView(context).apply {
                        setImageResource(icon)
                        imageTintList = ColorStateList.valueOf(ink)
                    },
                    LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)),
                )
                addView(ui.centered(label, size, 700, ink).apply { maxLines = 1 })
                setOnClickListener { show(target) }
            }
            addView(item, LinearLayout.LayoutParams(0, ui.dp(56), 1f))
        }
        tab(Screen.HOME, "Início", R.drawable.ic_home)
        tab(Screen.TODAY, "Hoje", R.drawable.ic_today)
        tab(Screen.NOTES, "Notas", R.drawable.ic_notes)
        tab(Screen.HISTORY, "Histórico", R.drawable.ic_history)
        tab(Screen.SETTINGS, "Ajustes", R.drawable.ic_settings)
    }

    // Primeiro uso

    private fun setup(): View {
        val now = steps[step]
        val go = ui.primary(now.button) { if (now.done()) nextStep() else now.ask() }
        val skip = ui.button("Agora não", ui.skin.background, height = 48) { nextStep() }
        update = {
            val done = now.done()
            go.text = if (done) "Continuar" else now.button
            skip.visibility = if (done) View.INVISIBLE else View.VISIBLE
        }
        return ui.column().apply {
            setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(16))
            addView(
                ui.row(8).apply {
                    steps.indices.forEach { i ->
                        val dot = View(context)
                        dot.background = ui.shape(if (i <= step) ui.accent else ui.skin.raised, 4)
                        addView(dot, LinearLayout.LayoutParams(0, ui.dp(8), 1f))
                    }
                },
                ui.wide().apply { bottomMargin = ui.dp(14) },
            )
            addView(ui.text("Passo ${step + 1} de ${steps.size}", color = ui.skin.soft))
            addView(RingView(context, ui.accent, now.icon), ui.wide(0, 1f))
            addView(ui.heading(now.title, 30f))
            addView(ui.text(now.text, 18f), ui.wide().apply { setMargins(0, ui.dp(12), 0, ui.dp(24)) })
            addView(go, ui.wide())
            addView(skip, ui.wide().apply { topMargin = ui.dp(4) })
        }
    }

    private fun nextStep() {
        if (step < steps.lastIndex) {
            step++
            show(Screen.SETUP)
        } else {
            step = 0
            prefs.setupDone = true
            show(Screen.HOME)
        }
    }

    // Início

    private fun home(): View {
        val toggle = ui.button("Ligar", ui.skin.raised, height = 44) { toggleService() }
        val scenic = ui.skin.scenic
        val words = ui.skin.words
        val ring = StageView.create(ui).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { if (Status.current.running) VoiceService.talk(context) else toggleService() }
        }
        val phase = ui.centered("", if (ui.skin == Skin.OWL) 28f else 24f, 800).apply { typeface = ui.titleFont() }
        val hint = ui.centered("", color = ui.skin.soft)
        val heard = if (scenic) ui.text("", 18f, 700, ui.inkAccent) else bubble(Palette.mix(ui.accent, ui.skin.card, 0.24f), Gravity.END)
        val reply = if (scenic) ui.text("", 19f, 500, ui.skin.ink).apply { maxLines = 5 } else bubble(ui.skin.raised, Gravity.START)
        val card = ui.note(10).apply {
            addView(heard)
            addView(reply)
        }
        val answer = AnswerView(ui) { open(Intent(Intent.ACTION_VIEW, it)) }
        stage = ring
        paper = { if (answer.visibility == View.VISIBLE) answer else card }
        // A resposta aparece junto com a fumaça do caldeirão.
        ring.onReveal = {
            reply.alpha = ring.reveal
            answer.reveal(ring.reveal)
        }
        update = {
            val now = Status.current
            toggle.text = if (now.running) "Desligar" else "Ligar"
            ring.show(now)
            backdrop?.refresh()
            ring.contentDescription = if (now.talking) "Parar de falar" else "Falar com ${prefs.name}"
            answer.show(now.answer)
            ring.onReveal()
            card.visibility = if (now.answer == null) View.VISIBLE else View.GONE
            phase.text = when (now.stage) {
                Status.Stage.OFF -> "Descansando"
                Status.Stage.WAITING -> words.waiting
                Status.Stage.LISTENING -> if (Status.ready) "Pode falar" else "Um instante"
                Status.Stage.SEARCHING -> words.searching
                Status.Stage.REPLYING -> if (now.scene == Status.Scene.BOARD) words.writing else "Respondendo"
            }
            hint.text = now.error ?: when (now.stage) {
                Status.Stage.OFF -> "Toque em Ligar para ele ouvir"
                Status.Stage.WAITING -> "Diga “${prefs.call}” ou toque ${words.touch}"
                Status.Stage.LISTENING -> words.listening
                else -> "Toque ${words.stop} para parar"
            }
            val empty = now.heard == null && now.reply == null && Status.words.isEmpty()
            heard.text = if (empty) "Que horas são?" else if (now.stage == Status.Stage.LISTENING && Status.words.isNotEmpty()) Status.words else now.heard
            reply.text = if (empty) "Experimente isso, “por que o céu é azul?” ou “toque Legião Urbana”." else now.reply
            heard.visibility = if (heard.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            reply.visibility = if (reply.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        return ui.column().apply {
            setPadding(ui.dp(20), ui.dp(24), ui.dp(20), ui.dp(4))
            addView(titleRow(prefs.name, toggle))
            addView(ring, ui.wide(0, 1f))
            addView(phase, ui.wide())
            addView(hint, ui.wide().apply { setMargins(0, ui.dp(4), 0, ui.dp(20)) })
            addView(card, ui.wide())
            addView(answer, ui.wide(0, if (scenic) 1.2f else 1.8f))
            // O cenário acompanha o lugar do personagem e do papel.
            addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                val top = view.top.toFloat()
                val scene = ring as? SceneView ?: return@addOnLayoutChangeListener
                backdrop?.room(top + ring.top + scene.middle, scene.unit, top + hint.bottom + ui.dp(12))
            }
        }
    }

    /** A fumaça passa por cima da tela inteira, sem receber toques. */
    private fun smokeOver() {
        val scene = stage as? SceneView ?: return
        val smoke = SmokeView(scene, paper)
        addContentView(smoke, android.view.ViewGroup.LayoutParams(-1, -1))
    }

    private fun bubble(fill: Int, side: Int) = ui.text("").apply {
        val big = ui.dp(22).toFloat()
        val small = ui.dp(6).toFloat()
        val (right, left) = if (side == Gravity.END) small to big else big to small
        background = GradientDrawable().apply {
            setColor(fill)
            cornerRadii = floatArrayOf(big, big, big, big, right, right, left, left)
        }
        maxLines = 4
        setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { gravity = side }
    }

    // Hoje

    private fun today(): View {
        val title = ui.text("", 20f, 800)
        val artist = ui.text("", color = ui.skin.soft)
        val events = ui.column(14)
        var loadedAt = 0L
        var playing = false
        val play = ui.iconButton(R.drawable.ic_play, "Tocar", 72, ui.accent, ui.skin.onAccent) {
            if (playing) music.pause() else music.resume()
        }
        val controls = ui.row(20).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(10), 0, 0)
            addView(ui.iconButton(R.drawable.ic_previous, "Anterior", 56, ui.skin.raised, ui.skin.text, music::previous))
            addView(play)
            addView(ui.iconButton(R.drawable.ic_next, "Próxima", 56, ui.skin.raised, ui.skin.text, music::next))
        }
        update = {
            if (SystemClock.elapsedRealtime() - loadedAt > 10_000 || loadedAt == 0L) {
                loadedAt = SystemClock.elapsedRealtime()
                loadEvents(events)
            }
            val track = music.track()
            playing = track?.playing == true
            title.text = track?.title ?: "Nada tocando"
            artist.text = when {
                track != null -> track.artist.orEmpty()
                music.hasAccess() -> "Peça uma música ou toque em continuar"
                else -> "Permita o controle de música em Ajustes para ver a faixa"
            }
            play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            play.contentDescription = if (playing) "Pausar" else "Tocar"
        }
        return page {
            addView(
                ui.column(4).apply {
                    addView(ui.heading("Hoje"))
                    addView(ui.text(LockActivity.longDate(LocalDateTime.now()), color = ui.skin.soft))
                },
            )
            addView(events)
            addView(
                ui.card().apply {
                    addView(ui.heading("Música", 20f), ui.wide().apply { bottomMargin = ui.dp(6) })
                    addView(title)
                    addView(artist)
                    addView(controls, ui.wide())
                },
            )
        }
    }

    private fun loadEvents(into: LinearLayout) {
        thread(name = "agenda") {
            val today = runCatching { agenda.day(LocalDate.now()) }.getOrNull()
            main.post { if (screen == Screen.TODAY && !isDestroyed) showEvents(into, today) }
        }
    }

    private fun showEvents(into: LinearLayout, all: List<Agenda.Event>?) {
        into.removeAllViews()
        val now = LocalDateTime.now()
        val events = all.orEmpty().filter { it.allDay || it.end > now }
        val message = when {
            !agenda.hasAccess() -> "Permita o acesso à agenda para ver seus compromissos."
            all == null -> "Não consegui abrir a agenda."
            events.isEmpty() -> "Nada mais marcado para hoje."
            else -> null
        }
        if (message != null) {
            into.addView(
                ui.card(12).apply {
                    addView(ui.heading("Agenda", 20f))
                    addView(ui.text(message))
                    if (!agenda.hasAccess()) {
                        addView(ui.button("Permitir agenda") { requestPermissions(Agenda.PERMISSIONS, 2) })
                    }
                },
            )
            return
        }
        val next = events.firstOrNull { !it.allDay }
        if (next != null) {
            val time = next.start.toLocalTime()
            val lead = if (next.start <= now) "Agora, até ${Say.time(next.end.toLocalTime())}" else "Próximo, ${Say.at(time)}"
            into.addView(
                ui.column(4).apply {
                    background = ui.pressable(ui.accent, 32)
                    setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(20))
                    addView(ui.text(lead, 16f, 700, ui.skin.onAccent))
                    addView(ui.text(next.title, 28f, 800, ui.skin.onAccent).apply { maxLines = 3 })
                    setOnClickListener { openEvent(next) }
                },
            )
        }
        val others = events - setOfNotNull(next)
        if (others.isEmpty()) return
        into.addView(
            ui.paper(4).apply {
                others.forEach { event ->
                    addView(
                        ui.row(14).apply {
                            minimumHeight = ui.dp(48)
                            val time = if (event.allDay) "Dia todo" else event.start.format(DateTimeFormatter.ofPattern("H:mm"))
                            addView(ui.text(time, 17f, 800, ui.inkAccent).apply { minWidth = ui.dp(54) })
                            addView(ui.text(event.title, 17f, 600, ui.skin.ink), LinearLayout.LayoutParams(0, -2, 1f))
                            setOnClickListener { openEvent(event) }
                        },
                    )
                }
            },
        )
    }

    /** Abre no app de agenda, onde dá para mudar ou apagar. */
    private fun openEvent(event: Agenda.Event) {
        val zone = if (event.allDay) ZoneOffset.UTC else ZoneId.systemDefault()
        open(
            Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.id))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.start.atZone(zone).toInstant().toEpochMilli())
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end.atZone(zone).toInstant().toEpochMilli()),
        )
    }

    // Notas

    private fun notes(): View {
        val all = Notes(this).all()
        val seen = Notes.version to Recitals.version
        val times = Recitals(this).all().sortedBy { it.next }
        update = { if (Notes.version to Recitals.version != seen) show(Screen.NOTES) }
        return page {
            addView(titleRow("Notas", null))
            addView(
                ui.row(8).apply {
                    addView(ui.button("Nova nota", height = 44) { openNote(null) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(ui.button("Nova lista", height = 44) { openNote(null, list = true) }, LinearLayout.LayoutParams(0, -2, 1f))
                },
                ui.wide(),
            )
            if (all.isEmpty()) {
                addView(ui.centered("Nenhuma nota ainda.", 18f), ui.wide().apply { topMargin = ui.dp(60) })
                addView(ui.centered("Nota é para texto livre. Diga “crie uma nota chamada ideias”.\n\nLista é para itens, um embaixo do outro. Diga “crie uma lista de compras”.", color = ui.skin.soft))
            }
            if (times.isNotEmpty()) addView(timesCard(times))
            all.forEach { note ->
                addView(
                    ui.paper(4).apply {
                        if (note.title.isNotEmpty()) addView(ui.heading(note.title, 20f, ui.skin.ink))
                        if (note.lines.isNotEmpty()) {
                            addView(
                                ui.text(if (note.list) note.shown else note.lines.joinToString("\n"), 16f, 500, ui.skin.ink).apply {
                                    maxLines = 4
                                    ellipsize = TextUtils.TruncateAt.END
                                },
                            )
                        }
                        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(note.changed), ZoneId.systemDefault())
                        addView(ui.text(at.format(DateTimeFormatter.ofPattern("d/M/yyyy, H:mm")), 13f, color = ui.skin.ink).apply { alpha = 0.7f })
                        isFocusable = true
                        setOnClickListener { openNote(note.id) }
                    },
                    ui.wide(),
                )
            }
            if (all.isNotEmpty()) addView(ui.text("Ficam só neste celular e somem se o app for desinstalado.", color = ui.skin.soft))
        }
    }

    private fun openNote(id: Long?, list: Boolean = false) {
        noteId = id
        noteList = list
        show(Screen.NOTE)
    }

    /** Título e texto livre, ou título e itens, gravados sozinhos enquanto a pessoa escreve. */
    private fun note(): View {
        val notes = Notes(this)
        val old = noteId?.let(notes::get)
        if (old == null) noteId = null else noteList = old.list
        val list = noteList
        val items = if (list) Items(old?.lines.orEmpty()) else null
        val title = writing("Título", 22f, 800).apply {
            setText(old?.title.orEmpty())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val body = writing("Escreva aqui", 17f, 500).apply {
            setText(old?.body.orEmpty())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            minLines = 10
            gravity = Gravity.TOP
        }
        fun now() = title.text.toString() to (items?.text() ?: body.text.toString())
        var kept = now()
        var seen = Notes.version to Recitals.version
        var ticks = 0
        keepNote = {
            val (head, text) = now()
            if (kept != now() && (noteId != null || head.isNotBlank() || text.isNotBlank())) {
                if (head.isBlank() && text.isBlank()) {
                    notes.remove(listOfNotNull(noteId?.let(notes::get)))
                    noteId = null
                    RecitalReceiver.check(this)
                } else {
                    noteId = notes.put(head, text, noteId, list).id
                }
                kept = now()
                seen = Notes.version to Recitals.version
            }
        }
        update = {
            // Um segundo de cada vez, para não gravar a cada letra.
            if (++ticks % 4 == 0) keepNote()
            Notes.open = noteId
            if (Notes.version to Recitals.version != seen && kept == now()) {
                show(if (noteId != null && notes.get(noteId!!) == null) Screen.NOTES else Screen.NOTE)
            }
        }
        return page {
            addView(titleRow(if (list) "Lista" else "Nota", ui.button("Pronto", height = 44) { show(Screen.NOTES) }))
            addView(
                ui.paper(4).apply {
                    addView(title, ui.wide())
                    addView(items?.view ?: body, ui.wide())
                },
                ui.wide(),
            )
            val times = Recitals(this@MainActivity).all().filter { noteId != null && it.note == noteId }
            if (times.isNotEmpty()) addView(timesCard(times))
            addView(
                ui.row(8).apply {
                    addView(ui.button("Enviar", height = 44) { saved(notes)?.let(::sendNote) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(ui.button("Apagar", height = 44) { eraseNote(notes) }, LinearLayout.LayoutParams(0, -2, 1f))
                },
                ui.wide(),
            )
            addView(ui.button("Marcar hora para ler", height = 44) { saved(notes)?.let { pickTime(it.id) } }, ui.wide())
            addView(
                ui.button(if (list) "Transformar em texto" else "Transformar em lista", height = 44) {
                    keepNote()
                    noteId?.let(notes::get)?.let { notes.put(it.title, it.body, it.id, !list) }
                    keepNote = {}
                    noteList = !list
                    show(Screen.NOTE)
                },
                ui.wide(),
            )
        }.also { page ->
            // Durante um ditado, a tela acompanha o que acabou de ser escrito.
            if (old != null && old.id == Notes.dictating) (page as ScrollView).post { page.scrollTo(0, page.getChildAt(0).height) }
        }
    }

    /** Os itens de uma lista, um embaixo do outro. Enter cria o próximo. */
    private inner class Items(lines: List<String>) {
        private val rows = ui.column()
        val view = ui.column(4).apply {
            addView(rows, ui.wide())
            addView(ui.button("Adicionar item", height = 44) { add("", focus = true) }, ui.wide())
        }

        init {
            lines.ifEmpty { listOf("") }.forEach { add(it.trim()) }
        }

        private fun fields() = (0 until rows.childCount).map { (rows.getChildAt(it) as LinearLayout).getChildAt(1) as EditText }

        fun text() = fields().map { it.text.toString().replace('\n', ' ').trim() }.filter { it.isNotEmpty() }.joinToString("\n")

        private fun add(text: String, at: Int = rows.childCount, focus: Boolean = false) {
            val row = ui.row()
            val field = writing("Item", 17f, 500).apply {
                setText(text)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_ACTION_NEXT
                // Um item comprido quebra a linha na tela, mas continua um só.
                setHorizontallyScrolling(false)
                maxLines = Int.MAX_VALUE
                setOnEditorActionListener { _, action, event ->
                    if (action != EditorInfo.IME_ACTION_NEXT && event?.action != KeyEvent.ACTION_DOWN) return@setOnEditorActionListener false
                    add("", rows.indexOfChild(row) + 1, focus = true)
                    true
                }
                setOnKeyListener { _, code, event ->
                    val erases = code == KeyEvent.KEYCODE_DEL && event.action == KeyEvent.ACTION_DOWN && this.text.isEmpty() && rows.childCount > 1
                    if (erases) remove(row)
                    erases
                }
            }
            row.addView(ui.text("•", 20f, 800, ui.skin.ink).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(22), -2))
            row.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(
                ui.text("×", 22f, 500, ui.skin.ink).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "Apagar item"
                    setOnClickListener { remove(row) }
                },
                LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)),
            )
            rows.addView(row, at, ui.wide())
            if (!focus) return
            field.requestFocus()
            getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }

        private fun remove(row: View) {
            val at = rows.indexOfChild(row)
            rows.removeView(row)
            if (rows.childCount == 0) return add("")
            fields()[(at - 1).coerceAtLeast(0)].run {
                requestFocus()
                setSelection(text.length)
            }
        }
    }

    /** Campo sem moldura, que parece escrito no papel. */
    private fun writing(label: String, size: Float, weight: Int) = EditText(this).apply {
        hint = label
        textSize = size
        typeface = ui.font(weight)
        setTextColor(ui.skin.ink)
        setHintTextColor(ui.skin.ink and 0x00ffffff or (0x80 shl 24))
        background = null
        setPadding(0, ui.dp(8), 0, ui.dp(8))
    }

    private fun saved(notes: Notes): Note? {
        keepNote()
        return noteId?.let(notes::get) ?: null.also { toast("Escreva algo primeiro") }
    }

    private fun eraseNote(notes: Notes) {
        keepNote()
        val note = noteId?.let(notes::get) ?: return show(Screen.NOTES)
        ui.dialog().setMessage("Apagar esta nota?")
            .setPositiveButton("Apagar") { _, _ ->
                keepNote = {}
                notes.remove(listOf(note))
                RecitalReceiver.check(this)
                show(Screen.NOTES)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun timesCard(times: List<Recital>) = ui.paper(4).apply {
        addView(ui.heading("Leituras marcadas", 20f, ui.skin.ink))
        addView(ui.text("Lê em voz alta mesmo com a tela bloqueada e no silencioso. Usa o volume do alarme.", color = ui.skin.ink))
        addView(
            ui.toggle("Ler também no Não perturbe", "Em alguns celulares, o silencioso liga o Não perturbe junto", prefs.readInDisturb, ui.skin.ink) { prefs.readInDisturb = it },
        )
        times.forEach { one ->
            addView(
                ui.text("${one.title(Notes(this@MainActivity))}: ${one.repeats()}", 17f, 500, ui.skin.ink).apply {
                    minimumHeight = ui.dp(48)
                    gravity = Gravity.CENTER_VERTICAL
                    contentDescription = "$text. Toque para mudar ou apagar"
                    setOnClickListener {
                        ui.dialog().setTitle(one.title(Notes(this@MainActivity))).setMessage("Lê ${one.repeats()}.")
                            .setPositiveButton("Mudar") { _, _ -> pickTime(one.note, one) }
                            .setNegativeButton("Fechar", null)
                            .setNeutralButton("Apagar") { _, _ -> changeTimes { it.remove(listOf(one)) } }
                            .show()
                    }
                },
                ui.wide(),
            )
        }
    }

    private fun changeTimes(change: (Recitals) -> Unit) {
        change(Recitals(this))
        RecitalReceiver.check(this)
    }

    /** Escolhe a hora e depois os dias. */
    private fun pickTime(note: Long?, old: Recital? = null) {
        val at = old?.time ?: LocalTime.of(8, 0)
        val theme = if (ui.skin.light) android.R.style.Theme_Material_Light_Dialog_Alert else 0
        TimePickerDialog(this, theme, { _, hour, minute -> pickDays(note, LocalTime.of(hour, minute), old) }, at.hour, at.minute, true).show()
    }

    private fun pickDays(note: Long?, time: LocalTime, old: Recital?) {
        val names = arrayOf("Segunda", "Terça", "Quarta", "Quinta", "Sexta", "Sábado", "Domingo")
        val chosen = BooleanArray(7) { old == null || DayOfWeek.of(it + 1) in old.days }
        ui.dialog().setTitle("Que dias, ${Say.at(time)}? Sem nenhum, lê uma vez só")
            .setMultiChoiceItems(names, chosen) { _, i, on -> chosen[i] = on }
            .setPositiveButton("Salvar") { _, _ ->
                changeTimes { times ->
                    old?.let { times.remove(listOf(it)) }
                    times.add(note, time, DayOfWeek.entries.filter { chosen[it.ordinal] }.toSet(), null, LocalDateTime.now())
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Manda uma cópia para outro app, como o Google Keep, o Samsung Notes ou o WhatsApp. */
    private fun sendNote(note: Note) = open(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, note.name)
                .putExtra(Intent.EXTRA_TEXT, listOf(note.title, note.shown).filter { it.isNotEmpty() }.joinToString("\n")),
            null,
        ),
    )

    // Histórico

    private fun history(): View {
        val entries = history.all().asReversed()
        return page {
            val clear = ui.button("Apagar tudo", height = 44) {
                ui.dialog()
                    .setMessage("Apagar todo o histórico?")
                    .setPositiveButton("Apagar") { _, _ ->
                        history.clear()
                        show(Screen.HISTORY)
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
            addView(titleRow("Histórico", clear.takeIf { entries.isNotEmpty() }))
            addView(ui.text("Fica só neste celular, com os últimos ${History.LIMIT} pedidos.", color = ui.skin.soft))
            if (entries.isEmpty()) {
                val message = if (prefs.keepHistory) "Nenhuma conversa guardada." else "O histórico está desligado."
                addView(
                    ui.centered(message, 18f),
                    ui.wide().apply { topMargin = ui.dp(60) },
                )
            }
            entries.forEach { entry ->
                addView(
                    ui.paper(4).apply {
                        addView(
                            ui.row(12).apply {
                                gravity = Gravity.TOP
                                addView(ui.text(entry.asked, 17f, 800, ui.skin.ink), LinearLayout.LayoutParams(0, -2, 1f))
                                addView(ui.text(moment(entry.at), color = ui.skin.inkSoft))
                            },
                        )
                        addView(ui.text(entry.did, color = ui.skin.ink))
                    },
                )
            }
        }
    }

    private fun moment(at: Long): String {
        val time = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
        val pattern = if (time.toLocalDate() == LocalDate.now()) "H:mm" else "d/M H:mm"
        return time.format(DateTimeFormatter.ofPattern(pattern))
    }

    // Ajustes

    private fun settings(): View = page {
        addView(ui.heading("Ajustes"))
        addView(skinCard())
        addView(colorCard())
        addView(voiceCard().also { voiceCardView = it })
        addView(nameCard())
        addView(
            ui.card(14).apply {
                addView(ui.heading("Quando ele ouvir você", 18f))
                addView(ui.toggle("Som", "Duas notas ao começar e uma mais grave ao parar", prefs.cueSound) { prefs.cueSound = it })
                addView(ui.toggle("Vibração", "Um toque curto quando você já pode falar", prefs.cueVibrate) { prefs.cueVibrate = it })
                addView(ui.toggle("Faixa na tela", "Aparece sobre os outros apps, com as palavras que ele entende", prefs.cueStrip) { prefs.cueStrip = it })
            },
        )
        addView(
            ui.card(14).apply {
                addView(ui.heading("Com a tela bloqueada", 18f))
                addView(
                    ui.toggle("Música, volume, pesquisa e hora", "Responde direto. Para começar uma música nova, pede o desbloqueio", prefs.answerLocked) { prefs.answerLocked = it },
                )
                addView(
                    ui.toggle("Alarme e timer", "Marca e repete a hora. Para cancelar, é preciso desbloquear", prefs.clockLocked) {
                        prefs.clockLocked = it
                    },
                )
                addView(
                    ui.toggle("Marcar compromisso", "Confirma com você por voz", prefs.scheduleLocked) {
                        prefs.scheduleLocked = it
                    },
                )
                addView(
                    ui.toggle("Anotar", "Escreve no bloco de notas. Para apagar, é preciso desbloquear", prefs.writeNotesLocked) {
                        prefs.writeNotesLocked = it
                    },
                )
                addView(
                    ui.toggle("Ler as notas em voz alta", "Quem estiver perto pode ouvir", prefs.readNotesLocked) {
                        prefs.readNotesLocked = it
                    },
                )
                addView(
                    ui.toggle("Ler a agenda em voz alta", "Quem estiver perto pode ouvir", prefs.readAgendaLocked) {
                        prefs.readAgendaLocked = it
                    },
                )
            },
        )
        addView(agendaCard())
        addView(researchCard())
        addView(
            ui.card().apply {
                addView(
                    ui.toggle("Aprender músicas", "Guarda neste celular o que toca no Spotify, para achar quando você pedir. Desligar apaga", prefs.learnMusic) {
                        prefs.learnMusic = it
                        if (!it) MusicMemory(this@MainActivity).clear()
                    },
                )
                addView(
                    ui.toggle("Guardar histórico", "Só o texto dos pedidos, neste celular", prefs.keepHistory) {
                        prefs.keepHistory = it
                    },
                )
            },
        )
        addView(sensitivityCard())
        addView(ui.button("Rever permissões") {
            step = 0
            show(Screen.SETUP)
        })
        addView(ui.button("Testes e medições") { show(Screen.TESTS) })
    }

    private fun nameCard(): View = ui.card(12).apply {
        addView(ui.heading("Nome e chamado", 18f))
        addView(nameField(), ui.wide())
        val state = ui.text("")
        val teach = ui.primary("") { if (hasMicrophone()) teachName() else askPermissions() }
        val forget = ui.button("Voltar para “Hey Jarvis”", height = 44) {
            prefs.taughtName = null
            NameModel.file(context).delete()
            nameChanged()
        }
        addView(state)
        addView(teach)
        addView(forget)
        var call = prefs.call
        nameChanged = {
            val taught = prefs.nameTaught
            state.text = if (taught) {
                "Para chamar, diga só “${prefs.name}”. Ele aprendeu com a sua voz."
            } else {
                "Para chamar, diga “Hey Jarvis”. Para usar só “${prefs.name}”, grave o nome ${NameLesson.TAKES} vezes."
            }
            teach.text = if (taught) "Gravar de novo" else "Ensinar “${prefs.name}”"
            forget.visibility = if (taught) View.VISIBLE else View.GONE
            if (prefs.call != call) {
                call = prefs.call
                VoiceService.reload(this@MainActivity)
            }
        }
        nameChanged()
    }

    /** A escuta para durante a aula, porque as duas usam o microfone. */
    private fun teachName() {
        val name = prefs.name
        val resume = Status.current.running
        VoiceService.stop(this)
        speaker?.stop()
        fun ask(count: Int, note: String?) = when {
            count == NameLesson.TAKES -> "Aprendendo. Leva alguns segundos."
            note != null -> "$note\n\n${count + 1} de ${NameLesson.TAKES}: diga “$name”."
            count == 0 -> "Fique em um lugar silencioso e fale do seu jeito normal. Espere um instante entre uma vez e outra." +
                "\n\n1 de ${NameLesson.TAKES}: diga “$name”."
            else -> "Boa!\n\n${count + 1} de ${NameLesson.TAKES}: diga “$name”."
        }
        val dialog = ui.dialog().setTitle("Ensinar o nome").setMessage(ask(0, null)).setNegativeButton("Cancelar", null).create()
        dialog.setCanceledOnTouchOutside(false)
        val lesson = NameLesson(applicationContext, { count, note -> dialog.setMessage(ask(count, note)) }) { error ->
            if (error == null) {
                prefs.taughtName = name
                prefs.threshold = 50
            }
            dialog.dismiss()
            if (screen == Screen.SETTINGS) show(Screen.SETTINGS)
            ui.dialog().setMessage(error ?: "Pronto! Agora é só dizer “$name”.").setPositiveButton("OK", null).show()
        }
        dialog.setOnDismissListener {
            lesson.cancel()
            this.lesson = null
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (resume) VoiceService.start(this)
        }
        this.lesson = dialog
        dialog.show()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lesson.start()
    }

    private fun agendaCard(): View = ui.card(12).apply {
        addView(ui.heading("Agenda", 18f))
        val target = runCatching { agenda.target() }.getOrNull()
        val text = when {
            !agenda.hasAccess() -> "Falta permitir o acesso à agenda."
            target == null -> "Nenhuma agenda encontrada. Confira sua conta no Google Agenda."
            else -> "Marca em ${target.name}, com 1 hora de duração e aviso 1 hora antes."
        }
        addView(ui.text(text))
        val all = if (target == null) emptyList() else agenda.targets()
        if (all.size > 1) {
            addView(ui.button("Trocar agenda") {
                val names = all.map { if (it.name == it.account) it.name else "${it.name} (${it.account})" }
                ui.dialog()
                    .setTitle("Marcar em")
                    .setSingleChoiceItems(names.toTypedArray(), all.indexOf(target)) { dialog, choice ->
                        prefs.calendarId = all[choice].id
                        dialog.dismiss()
                        show(Screen.SETTINGS)
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            })
        }
    }

    private fun researchCard(): View = ui.card(12).apply {
        val vault = KeyVault(context)
        addView(ui.heading("Pesquisa e perguntas", 18f))
        if (vault.has()) {
            addView(ui.text("Ligada, com o Gemini. Usa a Pesquisa Google se a sua chave permitir; senão, consulta a Wikipédia."))
            addView(ui.text(notice(), 14f, color = ui.skin.soft))
            addView(ui.button("Remover chave") {
                vault.clear()
                show(Screen.SETTINGS)
            })
            return@apply
        }
        addView(ui.text("Crie uma chave grátis no site do Google, copie e cole aqui."))
        addView(ui.text(notice(), 14f, color = ui.skin.soft))
        addView(ui.button("Criar chave no Google") {
            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
        })
        val field = field("Cole a chave aqui").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            typeface = ui.font(700)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
        }
        addView(field, ui.wide())
        lateinit var save: Button
        save = ui.primary("Salvar chave") {
            val key = field.text.toString().trim()
            if (key.isEmpty()) toast("Cole a chave primeiro") else saveKey(vault, key, save)
        }
        addView(save)
    }

    private fun notice() =
        if (ui.skin == Skin.CLINIC) "$NOTICE Nunca cite nomes nem casos de pacientes." else NOTICE

    /** Só guarda a chave depois que o Google a aceita. */
    private fun saveKey(vault: KeyVault, key: String, button: Button) {
        button.isEnabled = false
        button.text = "Conferindo"
        thread(name = "chave") {
            val error = runCatching {
                Research(key, prefs).check()
                vault.save(key)
            }.exceptionOrNull()
            main.post {
                if (isDestroyed) return@post
                toast(if (error == null) "Pesquisa ligada" else (error as? Research.Failure)?.message ?: "Não consegui guardar a chave")
                button.isEnabled = true
                button.text = "Salvar chave"
                if (error == null && screen == Screen.SETTINGS) show(Screen.SETTINGS)
            }
        }
    }

    private fun skinCard(): View = ui.card(14).apply {
        addView(ui.heading("Aparência", 18f))
        // Com letra grande, os nomes não cabem lado a lado.
        val stacked = resources.configuration.fontScale >= 1.2f
        addView(
            (if (stacked) ui.column(10) else ui.row(10)).apply {
                Skin.entries.forEach { skin ->
                    val on = skin == ui.skin
                    val look = Ui(context, skin, skin.defaultColor)
                    val option = ui.column(8).apply {
                        gravity = Gravity.CENTER
                        background = look.pressable(skin.background, 20)
                        foreground = GradientDrawable().apply {
                            cornerRadius = ui.dp(20).toFloat()
                            setStroke(ui.dp(3), if (on) ui.accent else Color.TRANSPARENT)
                        }
                        contentDescription = if (on) "${skin.label}, escolhido" else skin.label
                        isSelected = on
                        val sample = if (skin.scenic) Portrait(look) else null
                        addView(
                            ImageView(context).apply {
                                if (sample != null) setImageDrawable(sample) else setImageResource(R.drawable.ic_ring)
                                if (sample == null) imageTintList = ColorStateList.valueOf(look.accent)
                            },
                            LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)),
                        )
                        addView(look.centered(skin.label, 14f, 700))
                        setOnClickListener {
                            prefs.skin = skin
                            show(Screen.SETTINGS)
                            if (skin == Skin.CLINIC && !on) patientNotice()
                        }
                    }
                    addView(option, if (stacked) ui.wide(ui.dp(124)) else LinearLayout.LayoutParams(0, ui.dp(128), 1f))
                }
            },
        )
    }

    private fun patientNotice() {
        val history = if (prefs.keepHistory) "O histórico está ligado e guarda o texto dos pedidos." else "O histórico começa desligado."
        ui.dialog()
            .setTitle("Cuidado com dados de pacientes")
            .setMessage(
                "Nas pesquisas, não cite nomes nem casos: as perguntas vão para o Google, e o tema pode ir para a Wikipédia.\n\n" +
                    "Na agenda, prefira iniciais ou só “Sessão”. O nome do compromisso aparece na tela e pode ser lido em voz alta." +
                    "\n\n$history Você pode mudar isso em Ajustes.",
            )
            .setPositiveButton("Entendi", null)
            .show()
    }

    private fun colorCard(): View = ui.card(14).apply {
        addView(ui.heading(ui.skin.words.color, 18f))
        addView(
            ui.row().apply {
                Palette.colors(ui.skin).forEach { (name, color) ->
                    val on = color == prefs.color
                    val swatch = View(context).apply {
                        contentDescription = if (on) "$name, escolhida" else name
                        isFocusable = true
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(if (on) color else Color.TRANSPARENT)
                            setStroke(ui.dp(7), color)
                        }
                        setOnClickListener { paint(color) }
                    }
                    val cell = ui.column().apply {
                        gravity = Gravity.CENTER
                        addView(swatch, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
                    }
                    addView(cell, LinearLayout.LayoutParams(0, ui.dp(48), 1f))
                }
            },
        )
        val hsv = FloatArray(3).also { Color.colorToHSV(prefs.color, it) }
        addView(ui.text("Outra cor", weight = 700))
        addView(
            slider("Outra cor", 360, hsv[0].toInt(), {}) { paint(Color.HSVToColor(floatArrayOf(it.toFloat(), 0.65f, 1f))) }
                .apply {
                    progressDrawable = GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        IntArray(13) { Palette.readable(Color.HSVToColor(floatArrayOf(it * 30f, 0.65f, 1f)), ui.skin.light) },
                    ).apply {
                        cornerRadius = ui.dp(8).toFloat()
                        setSize(-1, ui.dp(16))
                    }
                    maxHeight = ui.dp(16)
                    minHeight = ui.dp(16)
                },
            ui.wide(ui.dp(48)),
        )
    }

    private fun voiceCard(): View = ui.card(12).apply {
        addView(ui.heading("Voz", 18f))
        val here = VoicePack.entries.filter { it.installed(context) }
        addView(
            if (here.isEmpty()) {
                ui.text("Usando a voz do celular. Baixe outras, que funcionam sem internet.")
            } else {
                ui.text("Toque para escolher e ouvir. Vale para a aparência ${ui.skin.label}.", 14f, color = ui.skin.soft)
            },
        )
        val waits = mutableListOf<() -> Boolean>()
        VoicePack.entries.forEach { pack ->
            addView(ui.text(if (pack == VoicePack.BRAZIL) "Brasileiras" else "Outras vozes", weight = 700))
            if (pack in here) {
                Voice.entries.filter { it.pack == pack }.chunked(if (pack == VoicePack.BRAZIL) 3 else 2).forEach { line ->
                    addView(ui.row(10).apply { line.forEach { addView(voiceButton(it.label, it), LinearLayout.LayoutParams(0, -2, 1f)) } })
                }
                addView(ui.button("Apagar estas vozes", height = 44) { deleteVoices(pack) })
            } else {
                val note = ui.text("", 14f, color = ui.skin.soft)
                val get = ui.primary("") { pack.download(context) }
                addView(note)
                addView(get)
                waits += {
                    val progress = pack.progress
                    get.isEnabled = progress == null
                    get.text = if (progress == null) "Baixar" else "Baixando, $progress%"
                    val what = if (pack == VoicePack.BRAZIL) "Clarice, Otávio e Vitor." else "10 vozes, femininas e masculinas."
                    note.text = pack.error ?: "$what São ${pack.megabytes} MB, uma vez só. Prefira o Wi-Fi e deixe o app aberto."
                    progress == null && pack.installed(context)
                }
            }
        }
        if (here.isNotEmpty()) addView(voiceButton("Voz do celular", null), ui.wide())
        // Os dois pacotes podem baixar juntos, então todos são atualizados antes de refazer a tela.
        if (waits.isNotEmpty()) update = { if (waits.map { it() }.any { it }) show(Screen.SETTINGS) }
        val pace = ui.text("", weight = 700)
        fun label(value: Int) {
            pace.text = "Velocidade: ${value + 70}%"
        }
        val start = (prefs.speed * 100).roundToInt() - 70
        label(start)
        addView(pace)
        addView(
            slider("Velocidade da voz", 60, start, ::label) {
                prefs.speed = (it + 70) / 100f
                sample()
            }.apply { progressTintList = ColorStateList.valueOf(ui.accent) },
            ui.wide(ui.dp(48)),
        )
        if (here.isNotEmpty()) {
            val makers = here.joinToString(" e ") { if (it == VoicePack.BRAZIL) "Phonon, da Gradium (uso não comercial)" else "Supertonic 3, da Supertone" }
            addView(ui.text("Vozes $makers. Nada do que ele fala sai do celular.", 14f, color = ui.skin.soft))
        }
    }

    private fun deleteVoices(pack: VoicePack) {
        val left = VoicePack.entries.any { it != pack && it.installed(this) }
        ui.dialog().setMessage("Apagar estas vozes do celular? " + if (left) "As outras continuam." else "Ele volta a usar a voz do celular.")
            .setPositiveButton("Apagar") { _, _ ->
                speaker?.stop()
                pack.delete(this)
                show(Screen.SETTINGS)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun voiceButton(label: String, voice: Voice?): View {
        val on = prefs.voice == voice
        return ui.button(label, if (on) ui.accent else ui.skin.raised, if (on) ui.skin.onAccent else ui.skin.text, 48) {
            prefs.voice = voice
            sample()
            // Troca só este cartão, para a tela não voltar ao topo.
            val card = voiceCardView ?: return@button
            val place = card.parent as LinearLayout
            val at = place.indexOfChild(card)
            val params = card.layoutParams
            place.removeViewAt(at)
            place.addView(voiceCard().also { voiceCardView = it }, at, params)
        }.apply {
            isSelected = on
            setPadding(ui.dp(6), paddingTop, ui.dp(6), paddingBottom)
            contentDescription = if (on) "$label, escolhida" else label
        }
    }

    /** Fala uma amostra com a voz e a velocidade escolhidas. */
    private fun sample() {
        val speaker = speaker ?: Speaker(this, prefs, {}, {}).also { speaker = it }
        speaker.speak("Oi, meu nome é ${prefs.name}. Como posso ajudar você hoje?", "amostra")
    }

    private fun paint(color: Int) {
        prefs.color = color
        show(Screen.SETTINGS)
    }

    private fun field(label: String) = EditText(this).apply {
        hint = label
        setHintTextColor(ui.skin.soft)
        isSingleLine = true
        textSize = 17f
        typeface = ui.font(700)
        setTextColor(ui.skin.text)
        background = ui.shape(ui.skin.raised, 20)
        setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12))
    }

    private fun nameField() = field("Nome do assistente").apply {
        setText(prefs.name)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        filters = arrayOf(InputFilter.LengthFilter(14))
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(value: Editable) {
                prefs.name = value.toString()
                nameChanged()
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
    }

    private fun sensitivityCard(): View = ui.card().apply {
        val value = ui.text("")
        fun label() {
            value.text = "${prefs.threshold}%. Diminua se ele não ouvir você; aumente se ativar sozinho."
        }
        label()
        addView(ui.heading("Exigência da ativação", 18f))
        addView(value)
        val change = { progress: Int ->
            prefs.threshold = progress + 10
            label()
        }
        addView(
            slider("Exigência da ativação", 80, prefs.threshold - 10, change) {
                if (Status.current.running) toast("Vale a partir da próxima ativação")
            }.apply { progressTintList = ColorStateList.valueOf(ui.accent) },
            ui.wide(ui.dp(48)),
        )
    }

    private fun slider(label: String, limit: Int, start: Int, change: (Int) -> Unit, end: (Int) -> Unit) =
        SeekBar(this).apply {
            max = limit
            progress = start
            contentDescription = label
            thumbTintList = ColorStateList.valueOf(ui.skin.text)
            progressBackgroundTintList = ColorStateList.valueOf(ui.skin.soft)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) change(value)
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit

                override fun onStopTrackingTouch(bar: SeekBar) = end(bar.progress)
            })
        }

    // Testes e medições

    private fun tests(): View {
        val measures = ui.text("")
        update = { measures.text = measures() }
        return page {
            addView(ui.heading("Testes e medições"))
            addView(testCard())
            addView(ui.button("Falar agora") {
                if (hasMicrophone()) VoiceService.talk(this@MainActivity) else askPermissions()
            })
            addView(ui.button("Spotify: tocar Legião Urbana") {
                toast("Tentando. O passo a passo aparece em Medições.")
                val search = SpotifySearch(applicationContext, music)
                search.play(Command.Play("Legião Urbana")) { Status.update { copy(music = search.report) }; Diary.detail("Teste do Spotify\n${search.report}") }
            })
            addView(ui.button("Baixar português sem internet") {
                val asked = hasMicrophone() && Transcriber.downloadPortuguese(this@MainActivity)
                toast(if (asked) "Pedido enviado ao Android" else "Não disponível neste celular")
            })
            addView(
                ui.card(12).apply {
                    addView(ui.heading("Medições", 18f))
                    addView(measures)
                },
            )
            addView(ui.button("Zerar medições") {
                resetMeasures()
                update()
            })
        }
    }

    private fun testCard(): View = ui.card(12).apply {
        addView(
            ui.toggle("Modo de teste", "Anota o que ele ouve, entende, faz e quanto demora", prefs.testMode) {
                Diary.turn(it)
                show(Screen.TESTS)
            },
        )
        val clinic = ui.skin == Skin.CLINIC
        val kept = if (clinic) "No Consultório, nenhuma frase é guardada." else "As frases que você diz são guardadas. De notas, agenda e alarmes, só ficam as palavras de comando."
        addView(ui.text("Fica só neste celular. $kept", 14f, color = ui.skin.soft))
        val done = Script.tests.count { Script.result(context, it.id) != null }
        if (prefs.testMode) addView(ui.button("Roteiro de testes ($done de ${Script.tests.size})") { show(Screen.SCRIPT) })
        if (prefs.testMode || Diary.all().isNotEmpty()) addView(ui.button("Ver e copiar relatório") { show(Screen.REPORT) })
    }

    private fun script(): View = page {
        addView(ui.heading("Roteiro de testes"))
        addView(ui.text("Versão ${Report.version(context)}. Faça na ordem que quiser.", color = ui.skin.soft))
        Script.tests.forEach { test ->
            val card = ui.card(12)
            fun fill() {
                card.removeAllViews()
                card.addView(ui.heading(test.title, 18f))
                card.addView(ui.text(test.how))
                val result = Script.result(this@MainActivity, test.id)
                fun choice(label: String, ok: Boolean): Button {
                    val on = result?.ok == ok
                    return ui.button((if (on) "✓ " else "") + label, if (on) ui.accent else ui.skin.raised, if (on) ui.skin.onAccent else ui.skin.text) {
                        Script.save(this@MainActivity, test.id, ok, result?.comment.orEmpty())
                        fill()
                        if (!ok) comment(test, ::fill)
                    }
                }
                card.addView(choice("Funcionou", true), ui.wide())
                card.addView(choice("Não funcionou", false), ui.wide())
                if (result == null) return
                if (result.comment.isNotEmpty()) card.addView(ui.text("“${result.comment}”", color = ui.skin.soft))
                card.addView(ui.button(if (result.comment.isEmpty()) "Comentar" else "Mudar comentário", height = 44) { comment(test, ::fill) })
            }
            fill()
            addView(card)
        }
        addView(ui.primary("Ver e copiar relatório") { show(Screen.REPORT) })
    }

    private fun comment(test: Script.Test, done: () -> Unit) {
        val old = Script.result(this, test.id) ?: return
        val field = field("O que aconteceu?").apply { setText(old.comment) }
        ui.dialog().setTitle("Comentário").setView(field)
            .setPositiveButton("Salvar") { _, _ ->
                Script.save(this, test.id, old.ok, field.text.toString())
                done()
            }
            .setNegativeButton("Agora não", null)
            .show()
    }

    /** Mostra exatamente o que vai ser copiado. */
    private fun report(): View {
        val entries = Report.fitting(Diary.all()).toMutableList()
        val phone = Report.phone(this, measures(music = false))
        val script = Report.script(this)
        return page {
            addView(ui.heading("Relatório"))
            addView(ui.text("Confira e apague o que não quiser mostrar. Depois copie e cole na conversa.", color = ui.skin.soft))
            addView(ui.primary("Copiar relatório") {
                val clip = ClipData.newPlainText("Relatório", Report.whole(phone, script, entries))
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                toast("Relatório copiado")
            })
            fun block(title: String, text: String) = addView(ui.card().apply {
                addView(ui.heading(title, 18f))
                addView(ui.text(text, 14f))
            })
            block("Celular", phone)
            block("Roteiro", script)
            addView(ui.heading("Diário", 20f))
            if (entries.isEmpty()) addView(ui.text(if (prefs.testMode) "Nada anotado ainda." else "O Modo de teste está desligado.", color = ui.skin.soft))
            entries.toList().forEach { entry ->
                val card = ui.card(4)
                card.addView(
                    titleRow(Report.moment(entry.id), ui.button("Apagar", height = 44) {
                        Diary.remove(entry.id)
                        entries.remove(entry)
                        removeView(card)
                    }, 16f),
                )
                card.addView(ui.text(Report.entry(entry), 14f))
                addView(card)
            }
            addView(ui.button("Apagar diário e roteiro") {
                ui.dialog().setMessage("Apagar todo o diário e as respostas do roteiro?")
                    .setPositiveButton("Apagar") { _, _ ->
                        Diary.clear()
                        Script.clear(this@MainActivity)
                        show(Screen.REPORT)
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            })
        }
    }

    private fun measures(music: Boolean = true): String {
        val now = Status.current
        val hours = (System.currentTimeMillis() - prefs.batteryStartAt) / 3_600_000.0
        val battery = if (prefs.batteryStart < 0) {
            "sem medição"
        } else {
            val used = prefs.batteryStart - VoiceService.batteryPercent(this)
            if (used < 0) "o celular foi carregado; zere as medições para medir de novo"
            else String.format(Locale.forLanguageTag("pt-BR"), "%d%% em %.1f h (sem carregar)", used, hours)
        }
        return listOfNotNull(
            "Bateria do celular usada: $battery",
            "Ativações: ${prefs.wakeCount}",
            now.transcription?.let { "Transcrição: $it" },
            now.listening?.let { "Última escuta: $it" },
            now.heardMs.takeIf { it > 0 }?.let { "Da ativação até entender (inclui sua fala): $it ms" },
            now.silenceMs.takeIf { it > 0 }?.let { "Espera depois da sua última palavra: $it ms" },
            now.replyMs.takeIf { it > 0 }?.let { "Da ativação até começar a responder: $it ms" },
            (now.replyMs - now.heardMs).takeIf { now.replyMs > 0 && now.heardMs in 1..now.replyMs }?.let { "De entender até começar a falar: $it ms" },
            "Músicas conhecidas: ${MusicMemory(this).size()}",
            now.music?.takeIf { music }?.let { "\nMúsica\n$it" },
            now.error?.let { "Atenção: $it" },
        ).joinToString("\n")
    }

    // Apoio

    private fun page(fill: LinearLayout.() -> Unit): View = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(
            ui.column(14).apply {
                setPadding(ui.dp(20), ui.dp(24), ui.dp(20), ui.dp(12))
                fill()
            },
        )
    }

    private fun titleRow(title: String, action: TextView?, size: Float = 28f) = ui.row(12).apply {
        minimumHeight = ui.dp(44)
        addView(ui.heading(title, size), LinearLayout.LayoutParams(0, -2, 1f))
        action?.let(::addView)
    }

    private fun toggleService() {
        if (Status.current.running) {
            prefs.enabled = false
            VoiceService.stop(this)
        } else if (!hasMicrophone()) {
            askPermissions()
        } else {
            prefs.enabled = true
            resetMeasures()
            VoiceService.start(this)
        }
    }

    private fun resetMeasures() {
        prefs.batteryStart = VoiceService.batteryPercent(this)
        prefs.batteryStartAt = System.currentTimeMillis()
        prefs.wakeCount = 0
    }

    private fun hasMicrophone() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun isDefaultAssistant() =
        VoiceInteractionService.isActiveService(this, ComponentName(this, AssistantService::class.java))

    private fun ignoresBatteryLimits() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun askPermissions() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) wanted += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(wanted.toTypedArray(), 1)
    }

    @SuppressLint("BatteryLife") // App de uso pessoal: a escuta contínua é a função principal.
    private fun askBattery() = open(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
    )

    private fun open(intent: Intent) {
        if (runCatching { startActivity(intent) }.isFailure) toast("Tela não encontrada neste celular")
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        private val TESTING = setOf(Screen.TESTS, Screen.SCRIPT, Screen.REPORT)
        private const val NOTES = "notas"
        private const val NOTE = "nota"

        fun notesIntent(context: Context, note: Long? = null): Intent =
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(NOTES, true).putExtra(NOTE, note ?: 0L)

        fun openNotes(context: Context, note: Long? = null) = context.startActivity(notesIntent(context, note))

        private const val NOTICE = "O que você disser e não for um comando do celular é tratado como pergunta e vai para o Google, que pode guardar e usar para melhorar " +
            "os produtos dele. O tema também pode ir para a Wikipédia. Não pesquise dados pessoais. Agenda, notas, histórico e música não são enviados."
        private val REQUIRED = Agenda.PERMISSIONS + Manifest.permission.RECORD_AUDIO
    }
}
