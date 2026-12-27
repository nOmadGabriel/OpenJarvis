package app.assistente

import android.content.Context

/** Configurações e medições. Nenhuma fala é gravada. */
class Prefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("assistente", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    var name: String
        get() = prefs.getString("name", null) ?: "Jarvis"
        set(value) = prefs.edit().putString("name", value.trim().ifEmpty { "Jarvis" }).apply()

    /** Confiança mínima, em porcentagem, para aceitar a palavra de ativação. */
    var threshold: Int
        get() = prefs.getInt("threshold", 50)
        set(value) = prefs.edit().putInt("threshold", value).apply()

    var batteryStart: Int
        get() = prefs.getInt("batteryStart", -1)
        set(value) = prefs.edit().putInt("batteryStart", value).apply()

    var batteryStartAt: Long
        get() = prefs.getLong("batteryStartAt", 0)
        set(value) = prefs.edit().putLong("batteryStartAt", value).apply()

    var wakeCount: Int
        get() = prefs.getInt("wakeCount", 0)
        set(value) = prefs.edit().putInt("wakeCount", value).apply()
}
