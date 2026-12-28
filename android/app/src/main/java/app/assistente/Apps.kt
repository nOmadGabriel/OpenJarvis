package app.assistente

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings

/** Encontra e abre os apps instalados pelo nome falado. A lista não sai do celular. */
class Apps(private val context: Context) {
    class Found(val label: String, val intent: Intent)

    fun find(said: String): Found? {
        val manager = context.packageManager
        val all = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(manager).toString() to it.activityInfo.packageName }
        fun open(app: Pair<String, String>) = manager.getLaunchIntentForPackage(app.second)?.let { Found(app.first, it) }
        val name = key(said)
        all.firstOrNull { key(it.first) == name }?.let { return open(it) }
        NICKNAMES[name]?.let { id -> all.firstOrNull { it.second == id } }?.let { return open(it) }
        KINDS.firstOrNull { name in it.names }?.let { kind ->
            val intent = kind.intent()
            if (intent.resolveActivity(manager) != null) return Found(said, intent)
        }
        return best(said, all.map { it.first })?.let { label -> open(all.first { it.first == label }) }
    }

    fun open(app: Found): Boolean =
        runCatching { context.startActivity(app.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private class Kind(val names: Set<String>, val intent: () -> Intent)

    companion object {
        private val NICKNAMES = mapOf(
            "zap" to "com.whatsapp", "zapzap" to "com.whatsapp", "whats" to "com.whatsapp", "watsapp" to "com.whatsapp",
            "insta" to "com.instagram.android", "face" to "com.facebook.katana", "playstore" to "com.android.vending",
            "lojadeaplicativos" to "com.android.vending", "maps" to "com.google.android.apps.maps",
        )

        private fun kind(category: String, vararg names: String) =
            Kind(names.toSet()) { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, category) }

        private val KINDS = listOf(
            Kind(setOf("relogio", "despertador", "alarme", "alarmes")) { Intent(AlarmClock.ACTION_SHOW_ALARMS) },
            Kind(setOf("camera")) { Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA) },
            Kind(setOf("configuracoes", "configuracao", "ajustes", "ajustesdocelular", "configuracoesdocelular")) { Intent(Settings.ACTION_SETTINGS) },
            Kind(setOf("telefone", "discador", "teclado")) { Intent(Intent.ACTION_DIAL) },
            kind(Intent.CATEGORY_APP_CALCULATOR, "calculadora"),
            kind(Intent.CATEGORY_APP_BROWSER, "navegador", "internet"),
            kind(Intent.CATEGORY_APP_MAPS, "mapa", "mapas", "gps"),
            kind(Intent.CATEGORY_APP_GALLERY, "galeria", "fotos"),
            kind(Intent.CATEGORY_APP_EMAIL, "email", "emails"),
            kind(Intent.CATEGORY_APP_MESSAGING, "mensagens", "sms"),
            kind(Intent.CATEGORY_APP_CONTACTS, "contatos"),
            kind(Intent.CATEGORY_APP_CALENDAR, "calendario", "googleagenda"),
        )

        private fun key(text: String) = AppointmentParser.fold(text).filter(Char::isLetterOrDigit)

        /** O nome mais parecido, ou nulo se nenhum convence. Aceita parte do nome e pequenos erros da transcrição. */
        fun best(said: String, labels: List<String>): String? {
            val name = key(said)
            if (name.length < 2) return null
            val words = AppointmentParser.fold(said).split(Regex("[^a-z0-9]+")).filter { it.length > 2 }
            return labels.distinct().mapNotNull { label ->
                val other = key(label)
                val parts = AppointmentParser.fold(label).split(Regex("[^a-z0-9]+"))
                val score = when {
                    other.isEmpty() -> null
                    other == name -> 0
                    other.startsWith(name) && name.length > 2 -> 1
                    words.isNotEmpty() && parts.containsAll(words) -> 2
                    other.length > 3 && name.startsWith(other) && words.any { it in parts } -> 3
                    distance(name, other) <= minOf(name.length, other.length) / 4 -> 4
                    else -> null
                }
                score?.let { label to it }
            }.minWithOrNull(compareBy({ it.second }, { it.first.length }))?.first
        }

        private fun distance(a: String, b: String): Int {
            var row = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val line = IntArray(b.length + 1)
                line[0] = i
                for (j in 1..b.length) line[j] = minOf(row[j] + 1, line[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                row = line
            }
            return row[b.length]
        }
    }
}
