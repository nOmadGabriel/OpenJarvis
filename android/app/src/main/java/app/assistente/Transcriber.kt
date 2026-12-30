package app.assistente

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Transcreve uma frase em português. Prefere o reconhecedor do sistema, que é mais rápido, pedindo para não usar a internet.
 * Se ele falhar, passa para o que roda no aparelho e, por último, para o do sistema com internet. Use na thread principal.
 * No Consultório, o que roda no aparelho vem antes, porque só ele garante que o áudio não sai do celular.
 */
class Transcriber(private val context: Context, private val onReady: () -> Unit = {}) {
    private enum class Way(val label: String) {
        DEVICE("no aparelho"), SYSTEM_OFFLINE("do sistema, sem internet"), SYSTEM("do sistema (pode usar internet)")
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var ways = order()
    private var way = ways.first()
    private var movedAt = 0L

    private fun order(): List<Way> {
        val quick = listOf(Way.SYSTEM_OFFLINE, Way.DEVICE, Way.SYSTEM)
        return (if (Prefs(context).skin == Skin.CLINIC) Way.entries else quick)
            .filter { it != Way.DEVICE || SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }
    }

    /** Frases seguidas em que houve voz, mas o reconhecedor não entendeu nada. */
    private var misses = 0

    val mode get() = way.label

    /** O que aconteceu na última escuta, para Testes e medições. */
    var report = ""
        private set

    /** Quanto o reconhecedor esperou depois da última palavra, em milissegundos. */
    var waited = 0L
        private set

    /** Quando o microfone ficou pronto na última escuta; 0 se não ficou. */
    var readyAt = 0L
        private set

    /** Outras formas de entender a última frase, da mais provável à menos. */
    var others = emptyList<String>()
        private set

    /**
     * [done] recebe a frase, ou nulo se nada foi entendido, e um código de erro (0 = nenhum).
     * Quando [complete] aceita o que já foi ouvido, não espera o silêncio que marca o fim da fala.
     */
    fun listen(complete: (String) -> Boolean = { false }, done: (String?, Int) -> Unit) {
        report = ""
        readyAt = 0
        val now = order()
        // Um silêncio pode parecer falha, então o preferido ganha outra chance depois de um tempo.
        if (now != ways || SystemClock.elapsedRealtime() - movedAt > AGAIN_MS) way = now.first()
        ways = now
        Status.words = ""
        attempt(ways.size + 1, complete, done)
    }

    private fun attempt(left: Int, complete: (String) -> Boolean, done: (String?, Int) -> Unit) {
        stop()
        others = emptyList()
        var finished = false
        var spoke = false
        var partial: String? = null
        var changedAt = 0L
        val began = SystemClock.elapsedRealtime()
        var readyIn = -1L
        var spokeIn = -1L
        var peak = -99f
        var most = 0
        fun finish(heard: String?, code: Int) {
            if (finished) return
            finished = true
            stop()
            // Alguns reconhecedores mostram a frase e, no fim, devolvem vazio.
            val quietly = code == 0 || code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            val text = heard ?: if (quietly) partial else null
            val error = if (text != null) 0 else code
            if (text != null) Status.words = text
            waited = if (partial == null) 0 else SystemClock.elapsedRealtime() - changedAt
            val result = if (error != 0) "código $error" else if (text == null) "vazio" else "ok"
            report += (if (report.isEmpty()) "" else "; ") + "${way.label}: $result" + if (spoke) ", ouviu voz" else ", não ouviu voz"
            report += ", pronto em $readyIn ms, voz em $spokeIn ms, volume ${peak.toInt()}" + if (partial == null) ", nenhuma palavra no caminho" else ""
            val kept = text?.split(' ')?.size ?: 0
            if (most > kept) report += ", perdeu palavras: ouviu $most, ficou com $kept"
            val quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == 0
            if (text != null) {
                misses = 0
            } else if (!quiet) {
                if (left > 1 && !spoke) {
                    // Ocupado costuma passar logo; nos outros erros, tenta o próximo reconhecedor.
                    if (error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY || left <= ways.size) advance()
                    main.postDelayed({ attempt(left - 1, complete, done) }, PAUSE_MS)
                    return
                }
                advance()
            } else if (spoke && ++misses >= MAX_MISSES) {
                misses = 0
                advance()
            }
            done(text, error)
        }
        val engine = create() ?: return finish(null, SpeechRecognizer.ERROR_CLIENT)
        recognizer = engine
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val all = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val text = all.firstOrNull()
                finish(text?.takeIf { it.isNotBlank() }, 0)
                others = all.drop(1).filter { it.isNotBlank() }
            }

            override fun onError(error: Int) = finish(null, error)
            override fun onReadyForSpeech(params: Bundle?) {
                if (finished) return
                readyIn = SystemClock.elapsedRealtime() - began
                Status.ready = true
                // Em uma nova tentativa, o aviso já foi dado.
                if (readyAt == 0L) onReady()
                readyAt = SystemClock.elapsedRealtime()
            }
            override fun onBeginningOfSpeech() {
                spoke = true
                spokeIn = SystemClock.elapsedRealtime() - began
            }
            override fun onRmsChanged(rmsdB: Float) {
                peak = maxOf(peak, rmsdB)
                Status.voice = ((rmsdB + 2) / 12).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            // Alguns reconhecedores só avisam o fim da fala.
            override fun onEndOfSpeech() {
                spoke = true
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
                if (text == null || text == partial || finished) return
                partial = text
                Status.words = text
                most = maxOf(most, text.split(' ').size)
                spoke = true
                changedAt = SystemClock.elapsedRealtime()
                main.removeCallbacksAndMessages(EARLY)
                if (complete(text)) main.postDelayed({ if (partial == text) finish(text, 0) }, EARLY, STEADY_MS)
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        main.postDelayed({ finish(null, SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }, TIMEOUT_MS)
        engine.startListening(
            request().putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, way != Way.SYSTEM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
    }

    /** Vai para o próximo reconhecedor e, depois do último, volta ao primeiro. */
    private fun advance() {
        movedAt = SystemClock.elapsedRealtime()
        way = ways[(ways.indexOf(way) + 1) % ways.size]
    }

    fun stop() {
        Status.ready = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
    }

    private fun create(): SpeechRecognizer? {
        if (way == Way.DEVICE) return SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        return systemService()?.let { SpeechRecognizer.createSpeechRecognizer(context, it) }
    }

    /** O reconhecedor padrão pode ser o nosso substituto vazio, então escolhe um de outro app. */
    private fun systemService(): ComponentName? {
        val found = context.packageManager
            .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != context.packageName }
        return PREFERRED.firstNotNullOfOrNull { name -> found.firstOrNull { it.packageName == name } }
            ?: found.firstOrNull()
    }

    companion object {
        private const val TIMEOUT_MS = 15_000L
        private const val AGAIN_MS = 10 * 60_000L
        private const val PAUSE_MS = 300L

        /** Um comando curto precisa ficar este tempo sem mudar, para não cortar "que horas são em Tóquio". */
        private const val STEADY_MS = 600L
        private val EARLY = Any()
        private const val MAX_MISSES = 2
        private val PREFERRED = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts")

        /** O que dizer quando o reconhecedor falha, em vez de culpar a fala da pessoa. */
        fun explain(error: Int) = when (error) {
            0, SpeechRecognizer.ERROR_NO_MATCH -> "Não entendi."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Não ouvi nada."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Estou sem permissão para usar o microfone. Confira em Ajustes, Rever permissões."
            else -> "O reconhecimento de voz do celular falhou. Código $error."
        }

        private fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)

        /** Pede ao Android o pacote de português para transcrever sem internet. */
        fun downloadPortuguese(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return false
            val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            engine.triggerModelDownload(request())
            Handler(Looper.getMainLooper()).postDelayed({ engine.destroy() }, 5_000)
            return true
        }
    }
}
