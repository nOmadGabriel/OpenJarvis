package app.assistente

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Transcreve uma frase em português. Prefere o reconhecedor que roda no aparelho e, se ele não
 * tiver o idioma, usa o do sistema, que pode enviar o áudio à internet. Use na thread principal.
 */
class Transcriber(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    val mode get() = if (onDevice) "no aparelho" else "do sistema (pode usar internet)"

    /** Outras formas de entender a última frase, da mais provável à menos. */
    var others = emptyList<String>()
        private set

    /** [done] recebe a frase, ou nulo se nada foi entendido, e um código de erro (0 = nenhum). */
    fun listen(done: (String?, Int) -> Unit) {
        stop()
        others = emptyList()
        val engine = create() ?: return done(null, SpeechRecognizer.ERROR_CLIENT)
        recognizer = engine
        var finished = false
        fun finish(text: String?, error: Int) {
            if (finished) return
            finished = true
            main.removeCallbacksAndMessages(null)
            stop()
            if (onDevice && error in RETRY_WITH_SYSTEM) {
                onDevice = false
                listen(done)
            } else {
                done(text, error)
            }
        }
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val all = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val text = all.firstOrNull()
                others = all.drop(1).filter { it.isNotBlank() }
                finish(text?.takeIf { it.isNotBlank() }, 0)
            }

            override fun onError(error: Int) = finish(null, error)
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                Status.voice = ((rmsdB + 2) / 12).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        main.postDelayed({ finish(null, SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }, TIMEOUT_MS)
        engine.startListening(request().putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5).also(::hint))
    }

    fun stop() {
        recognizer?.destroy()
        recognizer = null
    }

    /** Nomes de artistas fogem do português comum; os que a pessoa ouve ajudam o reconhecedor. */
    private fun hint(request: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val names = MusicMemory(context).artists(NAMES)
        if (names.isNotEmpty()) request.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(names))
    }

    private fun create(): SpeechRecognizer? {
        if (onDevice) return SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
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
        private const val NAMES = 40
        private val PREFERRED = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts")
        private val RETRY_WITH_SYSTEM = setOf(
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_CLIENT,
        )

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
