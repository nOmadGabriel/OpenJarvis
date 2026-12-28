package app.assistente

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/** Grava a pessoa dizendo o nome e ensina o app. Os avisos chegam na thread principal. */
class NameLesson(
    private val context: Context, private val onStep: (Int, String?) -> Unit, private val onEnd: (String?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var active = true

    fun start() {
        thread(name = "aula-do-nome") {
            val error = runCatching { teach(record()) }.fold({ it }) {
                Log.w("Assistente", "Nome não aprendido", it)
                "Não consegui gravar. Feche outros apps que usem o microfone e tente de novo."
            }
            if (active) main.post { if (active) onEnd(error) }
        }
    }

    fun cancel() {
        active = false
    }

    private fun step(count: Int, note: String?) = main.post { if (active) onStep(count, note) }

    @SuppressLint("MissingPermission") // Conferida antes de abrir a aula.
    private fun record(): List<Take> {
        val rate = WakeWordDetector.SAMPLE_RATE
        val format = AudioFormat.ENCODING_PCM_16BIT
        val size = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, format), rate)
        val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, format, size)
        val takes = mutableListOf<Take>()
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "microfone indisponível" }
            record.startRecording()
            val cutter = TakeCutter()
            val frame = ShortArray(TakeCutter.FRAME)
            var problem: TakeCutter.Problem? = null
            var since = SystemClock.elapsedRealtime()
            while (active && takes.size < TAKES) {
                check(record.read(frame, 0, frame.size) == frame.size) { "leitura do microfone falhou" }
                val take = cutter.feed(frame)
                val now = SystemClock.elapsedRealtime()
                if (take != null) {
                    takes += take
                    since = now
                    step(takes.size, null)
                } else if (cutter.problem != problem) {
                    problem = cutter.problem
                    if (problem == TakeCutter.Problem.SHORT) step(takes.size, "Ficou curto. Diga de novo.")
                    if (problem == TakeCutter.Problem.LONG) step(takes.size, "Diga só o nome e espere um instante.")
                    if (problem != null) since = now
                } else if (now - since > PATIENCE_MS) {
                    since = now
                    step(takes.size, "Não ouvi. Fale um pouco mais alto.")
                }
            }
        } finally {
            record.release()
        }
        return takes
    }

    /** Devolve o que deu errado, ou nulo se aprendeu. */
    private fun teach(takes: List<Take>): String? {
        if (!active) return null
        fun asset(name: String) = context.assets.open(name).use { it.readBytes() }
        val school = NameSchool(context.assets.open("nome.bin")) {
            WakeWordDetector(asset("melspectrogram.onnx"), asset("embedding_model.onnx"), null)
        }
        val lesson = school.learn(takes)
        if (!active) return null
        if (lesson.odd > 1) return "As gravações ficaram muito diferentes entre si. Tente em um lugar mais silencioso, sempre do mesmo jeito."
        if (lesson.model.base > COMMON) return "Esse nome se parece demais com palavras comuns. Tente um nome mais comprido."
        val file = NameModel.file(context)
        val draft = File(file.path + ".novo")
        lesson.model.save(draft)
        check(draft.renameTo(file)) { "chamado não gravado" }
        return null
    }

    companion object {
        const val TAKES = 5
        private const val PATIENCE_MS = 8_000L
        private const val COMMON = 0.95f
    }
}
