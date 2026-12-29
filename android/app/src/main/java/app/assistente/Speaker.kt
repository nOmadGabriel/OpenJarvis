package app.assistente

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Fala com a voz escolhida em Ajustes. Sem as vozes baixadas, ou se elas falharem, usa a do celular.
 * [onStart] e [onDone] recebem a identificação da fala, em qualquer thread.
 */
class Speaker(
    private val context: Context, private val prefs: Prefs, private val onStart: (String) -> Unit, private val onDone: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var phone: TextToSpeech
    private var phoneReady = false
    private var phoneFailed = false
    private var waiting: (() -> Unit)? = null
    @Volatile private var current: Speech? = null
    private var phoneTalk: Any? = null
    private var attributes = ATTRIBUTES

    init {
        phone = TextToSpeech(context) { status ->
            phoneReady = status == TextToSpeech.SUCCESS &&
                phone.setLanguage(Locale.forLanguageTag("pt-BR")) >= TextToSpeech.LANG_AVAILABLE
            phoneFailed = !phoneReady
            waiting?.invoke()
            waiting = null
        }
        phone.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = this@Speaker.onStart(id)
            override fun onDone(id: String) = this@Speaker.onDone(id)

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(id: String) = this@Speaker.onDone(id)
            override fun onError(id: String, code: Int) = this@Speaker.onDone(id)
        })
    }

    /** Carrega a voz enquanto a pessoa ainda está falando. */
    fun prepare() {
        val pack = prefs.voice?.pack ?: return
        thread(name = "voz-preparo") { runCatching { VoiceEngine.load(context, pack) } }
    }

    /** [loud] sai pelo som do despertador, que toca também no silencioso. */
    fun speak(text: String, id: String, loud: Boolean = false) = open(id, loud).run {
        add(text)
        end()
    }

    /** Uma fala que pode receber o texto aos poucos. Use na thread principal. */
    interface Talk {
        fun add(text: String)

        /** Não vem mais texto. Só depois disso a fala termina. */
        fun end()
    }

    /** Começa uma fala antes de o texto inteiro existir. */
    fun open(id: String, loud: Boolean = false): Talk {
        stop()
        attributes = if (loud) LOUD else ATTRIBUTES
        val voice = prefs.voice
        if (voice != null) return Speech(id, voice, prefs.speed).also { current = it; it.start() }
        // A voz do celular fala tudo de uma vez, no fim.
        return object : Talk {
            private val all = StringBuilder()
            private val mine = Any().also { phoneTalk = it }

            override fun add(text: String) {
                all.append(text).append('\n')
            }

            override fun end() {
                if (phoneTalk === mine) usePhone(all.toString().trim(), id)
            }
        }
    }

    private fun usePhone(text: String, id: String) {
        if (!phoneReady && !phoneFailed) {
            waiting = { usePhone(text, id) }
            return
        }
        if (phoneFailed) Status.update { copy(error = "Sem voz em português") }
        phone.setSpeechRate(prefs.speed)
        if (phoneReady) phone.setAudioAttributes(attributes)
        val asked = phoneReady &&
            phone.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS
        if (!asked) onDone(id)
    }

    fun stop() {
        waiting = null
        phoneTalk = null
        current?.alive = false
        current = null
        phone.stop()
    }

    fun shutdown() {
        stop()
        phone.shutdown()
    }

    /** Prepara as frases em uma thread e toca em outra, para a voz começar antes de o texto acabar. */
    private inner class Speech(private val id: String, private val voice: Voice, private val speed: Float) : Talk {
        @Volatile var alive = true
        private val sound = attributes
        private val rate = voice.rate
        private val ready = LinkedBlockingQueue<FloatArray>()
        private val texts = LinkedBlockingQueue<String>()
        private val said = StringBuffer()

        /** O que ainda falta falar se a voz falhar no meio. */
        @Volatile private var failedFrom: String? = null

        override fun add(text: String) = texts.put(text)

        override fun end() = texts.put(NO_MORE)

        /** O próximo texto, ou nulo se não vem mais nada. */
        private fun next(): String? {
            while (alive) {
                val text = texts.poll(200, TimeUnit.MILLISECONDS) ?: continue
                if (text === NO_MORE) return null
                said.append(text).append('\n')
                return text
            }
            return null
        }

        fun start() {
            val making = thread(name = "voz-preparo") {
                var first = true
                while (failedFrom == null) {
                    val text = next() ?: break
                    // As brasileiras entregam o som enquanto fazem a frase, então ela não precisa ser cortada.
                    make(if (voice.pack == VoicePack.BRAZIL) Supertonic.sentences(text) else Supertonic.phrases(text, first))
                    first = false
                }
                if (failedFrom != null) while (true) failedFrom += "\n" + (next() ?: break)
                ready.put(END)
            }
            thread(name = "voz") {
                runCatching(::play).onFailure {
                    Log.w(TAG, "Som não tocou", it)
                    making.join()
                    if (failedFrom == null) failedFrom = said.toString()
                }
                main.post { finish() }
            }
        }

        private fun make(phrases: List<String>) {
            for ((i, phrase) in phrases.withIndex()) {
                var made = false
                val done = runCatching {
                    VoiceEngine.speak(context, phrase, voice, speed, { alive }) {
                        made = true
                        ready.put(it)
                    }
                }.onFailure {
                    Log.w(TAG, "Voz do app falhou", it)
                    // Se parte da frase já saiu, repetir seria pior que seguir para a próxima.
                    failedFrom = phrases.drop(if (made) i + 1 else i).joinToString(" ")
                }
                if (done.isFailure || !alive) break
            }
        }

        private fun finish() {
            if (!alive || current !== this) return
            current = null
            failedFrom?.trim()?.ifEmpty { null }?.let { usePhone(it, id) } ?: onDone(id)
        }

        private fun play() {
            val format = AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            val least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val track = AudioTrack.Builder().setAudioAttributes(sound).setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(least, rate)).setTransferMode(AudioTrack.MODE_STREAM).build()
            try {
                var written = 0
                while (alive) {
                    val sound = ready.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    if (sound === END) break
                    if (written == 0) {
                        // O Phonon não muda o ritmo sozinho; o Android muda sem alterar o tom.
                        if (voice.pack == VoicePack.BRAZIL && speed != 1f) {
                            runCatching { track.playbackParams = track.playbackParams.setSpeed(speed).setPitch(1f) }
                        }
                        track.play()
                        onStart(id)
                    }
                    written += write(track, sound)
                }
                if (alive && written > 0) drain(track, written)
            } finally {
                runCatching { track.pause() }
                track.release()
            }
        }

        /** Em pedaços curtos, para um toque interromper na hora. */
        private fun write(track: AudioTrack, sound: FloatArray): Int {
            var at = 0
            while (alive && at < sound.size) {
                val done = track.write(sound, at, minOf(rate / 20, sound.size - at), AudioTrack.WRITE_BLOCKING)
                check(done > 0) { "saída de som retornou $done" }
                at += done
            }
            return at
        }

        /** Espera tocar o que ficou na fila do Android; desiste se o som parar de andar. */
        private fun drain(track: AudioTrack, written: Int) {
            track.stop()
            var last = -1
            var movedAt = SystemClock.elapsedRealtime()
            while (alive) {
                val at = track.playbackHeadPosition
                if (at >= written) return
                val now = SystemClock.elapsedRealtime()
                if (at != last) movedAt = now else if (now - movedAt > 600) return
                last = at
                Thread.sleep(20)
            }
        }
    }

    companion object {
        private const val TAG = "Assistente"
        private val END = FloatArray(0)
        private val NO_MORE = String(CharArray(0))

        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val LOUD: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
