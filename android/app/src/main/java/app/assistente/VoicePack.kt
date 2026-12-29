package app.assistente

import android.content.Context
import android.util.Log
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.concurrent.thread
import org.itadaki.bzip2.BZip2InputStream

/** Vozes que rodam no próprio celular. São baixadas uma vez, porque não cabem bem no instalador. */
enum class VoicePack(
    private val folder: String, private val url: String, private val sha256: String, private val size: Long, private val room: Int, val files: Set<String>,
) {
    /** Phonon 40M, com três vozes brasileiras. */
    BRAZIL(
        "vozes-brasil", "https://raw.githubusercontent.com/nOmadGabriel/OpenJarvis/claude/apk/vozes-brasileiras-1.tar.bz2",
        "9d4feb4b585644ef9f3acb5803aa7c0aa998ae855a2e4fe64cd5412c407db0c2", 61_755_590L, 150,
        setOf("config.json", "tokenizer.json", "model.q8.gguf", "clarice.safetensors", "otavio.safetensors", "vitor.safetensors", "LICENSE"),
    ),

    /** Supertonic 3, com dez vozes que falam muitas línguas. */
    WORLD(
        "vozes", "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
        "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427", 128_774_318L, 200,
        setOf(
            "duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx", "vocoder.int8.onnx",
            "voice.bin", "unicode_indexer.bin", "LICENSE",
        ),
    );

    val megabytes get() = ((size + 500_000) / 1_000_000).toInt()

    /** Porcentagem já baixada, ou nulo quando não está baixando. */
    @Volatile var progress: Int? = null
        private set
    @Volatile var error: String? = null
        private set

    fun folder(context: Context) = File(context.noBackupFilesDir, folder)

    fun installed(context: Context) = folder(context).isDirectory

    @Synchronized
    fun download(context: Context) {
        if (progress != null || installed(context)) return
        progress = 0
        error = null
        val app = context.applicationContext
        thread(name = "vozes") {
            error = runCatching { fetch(app) }.exceptionOrNull()?.let {
                Log.w("Assistente", "Vozes não baixadas", it)
                (it as? Refused)?.message ?: "Não consegui baixar. Veja a internet e tente de novo."
            }
            progress = null
        }
    }

    fun delete(context: Context) {
        VoiceEngine.release()
        folder(context).deleteRecursively()
    }

    private class Refused(message: String) : Exception(message)

    private fun fetch(context: Context) {
        val draft = File(context.noBackupFilesDir, "$folder-baixando")
        draft.deleteRecursively()
        draft.mkdirs()
        try {
            if (draft.usableSpace < room * 1_000_000L) throw Refused("Falta espaço no celular. Libere uns $room MB e tente de novo.")
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            try {
                connection.inputStream.buffered(1 shl 16).use { unpack(it, draft, sha256) { read -> progress = (read * 100 / size).toInt().coerceIn(0, 100) } }
            } finally {
                connection.disconnect()
            }
            check(draft.renameTo(folder(context))) { "pasta das vozes não criada" }
        } finally {
            draft.deleteRecursively()
        }
    }

    /** Abre o pacote enquanto ele chega e só o aceita se a soma de verificação conferir. */
    fun unpack(source: InputStream, into: File, sha256: String, onRead: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        val counted = object : DigestInputStream(source, digest) {
            override fun read(): Int = super.read().also { if (it >= 0) onRead(++count) }

            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
                if (it > 0) {
                    count += it
                    onRead(count)
                }
            }
        }
        val packed = counted.buffered(1 shl 16)
        untar(BZip2InputStream(packed, false), into)
        packed.copyTo(object : java.io.OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        })
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == sha256) { "soma de verificação inesperada: $actual" }
        check(files.all { File(into, it).isFile }) { "pacote incompleto" }
    }

    private fun untar(tar: InputStream, into: File) {
        val header = ByteArray(512)
        val buffer = ByteArray(1 shl 16)
        while (fill(tar, header) && header[0] != 0.toByte()) {
            fun field(from: Int, size: Int) = String(header, from, size, Charsets.US_ASCII).trimEnd('\u0000', ' ')
            val name = field(0, 100).substringAfterLast('/')
            var left = field(124, 12).trim().toLong(8)
            val padding = (512 - left % 512) % 512
            // Só os nomes esperados são gravados, e sempre dentro da pasta.
            val out = if (name in files) File(into, name).outputStream() else null
            out.use {
                while (left > 0) {
                    val read = tar.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    check(read > 0) { "pacote cortado" }
                    it?.write(buffer, 0, read)
                    left -= read
                }
            }
            check(fill(tar, ByteArray(padding.toInt()))) { "pacote cortado" }
        }
        while (tar.read(buffer) > 0) Unit
    }

    private fun fill(input: InputStream, into: ByteArray): Boolean {
        var at = 0
        while (at < into.size) {
            val read = input.read(into, at, into.size - at)
            if (read < 0) return false
            at += read
        }
        return true
    }
}
