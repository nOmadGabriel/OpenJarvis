package app.assistente

import android.content.Context
import java.io.File

/** Pedidos em texto, guardados só no aparelho: uma linha por conversa, das mais antigas às novas. */
class History(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "historico.tsv"))

    data class Entry(val at: Long, val asked: String, val did: String)

    fun all(): List<Entry> = synchronized(LOCK) {
        if (!file.exists()) return emptyList()
        file.readLines().mapNotNull { line ->
            val parts = line.split('\t')
            val at = parts[0].toLongOrNull()
            if (parts.size == 3 && at != null) Entry(at, parts[1], parts[2]) else null
        }
    }

    fun add(entry: Entry): Unit = synchronized(LOCK) {
        val kept = (all() + entry).takeLast(LIMIT)
        file.writeText(kept.joinToString("") { "${it.at}\t${clean(it.asked)}\t${clean(it.did)}\n" })
    }

    fun clear() {
        synchronized(LOCK) { file.delete() }
    }

    private fun clean(text: String) = text.replace(Regex("\\s+"), " ").trim()

    companion object {
        const val LIMIT = 200
        private val LOCK = Any()
    }
}
