package app.assistente

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** Tela única: preparo do aparelho, testes e medições. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var music: MusicController
    private lateinit var column: LinearLayout
    private lateinit var status: TextView
    private lateinit var measures: TextView
    private lateinit var toggle: Button
    private lateinit var steps: List<Pair<Button, () -> Boolean>>

    private val refresh = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        music = MusicController(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(this).apply { addView(column) }
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }

        status = text(18f)
        toggle = button("Ligar") { toggleService() }

        title("1. Preparar o celular")
        steps = listOf(
            button("Permitir microfone e avisos") { askPermissions() } to ::hasMicrophone,
            button("Escolher como assistente padrão") {
                open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            } to ::isDefaultAssistant,
            button("Tirar limite de bateria") { askBattery() } to ::ignoresBatteryLimits,
            button("Permitir controle de música") {
                open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } to { music.hasAccess() },
        )
        button("Baixar português sem internet") {
            val asked = hasMicrophone() && Transcriber.downloadPortuguese(this)
            toast(if (asked) "Pedido enviado ao Android" else "Não disponível neste celular")
        }

        title("2. Seu assistente")
        val name = EditText(this).apply {
            hint = "Nome do assistente"
            setSingleLine()
            setText(prefs.name)
        }
        column.addView(name)
        button("Salvar nome") {
            prefs.name = name.text.toString()
            toast("Nome salvo: ${prefs.name}")
        }
        val sensitivity = text(14f)
        fun showSensitivity() {
            sensitivity.text = "Exigência da ativação: ${prefs.threshold}%. " +
                "Diminua se ele não ouvir você; aumente se ativar sozinho."
        }
        showSensitivity()
        column.addView(SeekBar(this).apply {
            max = 80
            progress = prefs.threshold - 10
            contentDescription = "Exigência da ativação"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    prefs.threshold = value + 10
                    showSensitivity()
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit

                override fun onStopTrackingTouch(bar: SeekBar) {
                    if (Status.current.running) toast("Vale a partir da próxima ativação")
                }
            })
        })

        title("3. Testar")
        button("Falar agora") {
            if (hasMicrophone()) VoiceService.talk(this) else askPermissions()
        }
        button("Spotify: tocar Legião Urbana") {
            toast(
                when (music.play("Legião Urbana")) {
                    MusicController.PlayResult.SESSION -> "Busca enviada ao Spotify"
                    MusicController.PlayResult.APP_OPENED -> "Spotify aberto com a busca"
                    MusicController.PlayResult.NOT_INSTALLED -> "Spotify não encontrado"
                },
            )
        }

        title("4. Medições")
        measures = text(14f)
        button("Zerar medições") {
            resetMeasures()
            render()
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        main.post(refresh)
    }

    override fun onPause() {
        main.removeCallbacks(refresh)
        super.onPause()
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

    @SuppressLint("SetTextI18n")
    private fun render() {
        val now = Status.current
        status.text = listOfNotNull(
            now.phase,
            now.heard?.let { "Você: $it" },
            now.reply?.let { "${prefs.name}: $it" },
            now.error?.let { "Atenção: $it" },
        ).joinToString("\n")
        toggle.text = if (now.running) "Desligar" else "Ligar"
        for ((button, done) in steps) {
            val label = button.tag as String
            button.text = if (done()) "✓ $label" else label
        }
        val hours = (System.currentTimeMillis() - prefs.batteryStartAt) / 3_600_000.0
        val battery = if (prefs.batteryStart < 0) {
            "sem medição"
        } else {
            val used = prefs.batteryStart - VoiceService.batteryPercent(this)
            String.format(Locale.forLanguageTag("pt-BR"), "%d%% em %.1f h (sem carregar)", used, hours)
        }
        measures.text = listOfNotNull(
            "Bateria do celular usada: $battery",
            "Ativações: ${prefs.wakeCount}",
            now.transcription?.let { "Transcrição: $it" },
            now.heardMs.takeIf { it > 0 }?.let { "Da ativação até entender (inclui sua fala): $it ms" },
            now.replyMs.takeIf { it > 0 }?.let { "Da ativação até começar a responder: $it ms" },
            now.music?.let { "Música: $it" },
        ).joinToString("\n")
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

    private fun title(value: String) = text(20f).apply {
        text = value
        setPadding(0, column.paddingTop, 0, 0)
        isAccessibilityHeading = true
    }

    private fun text(size: Float) = TextView(this).apply {
        textSize = size
        column.addView(this)
    }

    private fun button(label: String, action: (View) -> Unit) = Button(this).apply {
        text = label
        tag = label
        isAllCaps = false
        setOnClickListener(action)
        column.addView(this)
    }
}
