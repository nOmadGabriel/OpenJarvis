package app.assistente

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Conversa mostrada sobre a tela bloqueada. Some sozinha quando a resposta termina. */
class LockActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var update: () -> Unit
    private var idleTicks = 0

    private val tick = object : Runnable {
        override fun run() {
            update()
            idleTicks = if (Status.current.talking) 0 else idleTicks + 1
            // Uma resposta de pesquisa fica mais tempo, para dar para ler.
            if (idleTicks > if (Status.current.answer == null) IDLE_TICKS else READING_TICKS) finish() else main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val ui = Ui(this, prefs.color)
        val clock = ui.centered("", 84f, 700)
        val date = ui.centered("", 18f)
        val ring = RingView(this, ui.accent, R.drawable.ic_mic)
        val message = ui.centered("", 22f, 800)
        val answer = AnswerView(ui) { link ->
            unlock { startActivity(Intent(Intent.ACTION_VIEW, link)) }
        }
        val card = ui.card(4).apply {
            addView(ui.centered(prefs.name, 16f, 700, ui.accent))
            addView(message)
        }
        ring.contentDescription = "Parar de falar"
        ring.setOnClickListener { if (Status.current.talking) VoiceService.talk(this) }
        val content = ui.column().apply {
            addView(clock)
            addView(date)
            addView(ring, ui.wide(0, 1f))
            addView(card, ui.wide())
            addView(answer, ui.wide(0, 1.8f))
            addView(
                ui.button("Desbloquear", Palette.BACKGROUND) { unlock {} },
                LinearLayout.LayoutParams(ui.wide()).apply { topMargin = ui.dp(12) },
            )
        }
        content.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(ui.dp(24), bars.top + ui.dp(40), ui.dp(24), bars.bottom + ui.dp(12))
            WindowInsets.CONSUMED
        }
        setContentView(content)
        update = {
            val now = LocalDateTime.now()
            clock.text = now.format(DateTimeFormatter.ofPattern("H:mm"))
            date.text = longDate(now)
            val status = Status.current
            ring.talking = status.talking
            content.keepScreenOn = status.talking
            answer.show(status.answer)
            card.visibility = if (status.answer == null) View.VISIBLE else View.GONE
            clock.textSize = if (status.answer == null) 84f else 48f
            message.text = when {
                status.reply != null -> status.reply
                status.stage == Status.Stage.LISTENING -> "Ouvindo você"
                status.stage == Status.Stage.SEARCHING -> "Pesquisando"
                else -> "Certo."
            }
        }
        update()
    }

    private fun unlock(then: () -> Unit) {
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    runCatching(then)
                    finish()
                }
            },
        )
    }

    override fun onStart() {
        super.onStart()
        idleTicks = 0
        main.post(tick)
    }

    override fun onStop() {
        main.removeCallbacks(tick)
        super.onStop()
    }

    companion object {
        private const val TICK_MS = 200L
        private const val IDLE_TICKS = 12
        private const val READING_TICKS = 100

        /** Se o Android não deixar abrir a tela, a conversa continua só por voz. */
        fun show(context: Context) {
            val intent = Intent(context, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
                .onFailure { Log.w("Assistente", "Tela de conversa não abriu", it) }
        }

        fun longDate(now: LocalDateTime): String =
            now.format(DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", Locale.forLanguageTag("pt-BR")))
                .replaceFirstChar { it.uppercase() }
    }
}
