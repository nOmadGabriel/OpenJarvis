package app.assistente

import android.content.Context

/** Configurações e medições. */
class Prefs(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("assistente", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    /** Toca ao começar e ao parar de ouvir. */
    var cueSound: Boolean
        get() = prefs.getBoolean("cueSound", true)
        set(value) = prefs.edit().putBoolean("cueSound", value).apply()

    /** Vibra quando o microfone fica pronto. */
    var cueVibrate: Boolean
        get() = prefs.getBoolean("cueVibrate", true)
        set(value) = prefs.edit().putBoolean("cueVibrate", value).apply()

    /** Mostra a faixa por cima dos outros apps enquanto ouve. */
    var cueStrip: Boolean
        get() = prefs.getBoolean("cueStrip", true)
        set(value) = prefs.edit().putBoolean("cueStrip", value).apply()

    /** Guarda o diário do Modo de teste. */
    var testMode: Boolean
        get() = prefs.getBoolean("testMode", false)
        set(value) = prefs.edit().putBoolean("testMode", value).apply()

    /** Até quando os encerramentos do app já estão no diário. */
    var exitsSeen: Long
        get() = prefs.getLong("exitsSeen", 0)
        set(value) = prefs.edit().putLong("exitsSeen", value).apply()

    /** Lê as notas marcadas mesmo com o Não perturbe ligado. */
    var readInDisturb: Boolean
        get() = prefs.getBoolean("readInDisturb", false)
        set(value) = prefs.edit().putBoolean("readInDisturb", value).apply()

    var name: String
        get() = prefs.getString("name", null) ?: "Jarvis"
        set(value) = prefs.edit().putString("name", value.trim().ifEmpty { "Jarvis" }).apply()

    /** Nome que a pessoa ensinou com a própria voz. */
    var taughtName: String?
        get() = prefs.getString("taughtName", null)
        set(value) = prefs.edit().putString("taughtName", value).apply()

    val nameTaught get() = name.equals(taughtName, ignoreCase = true)

    /** O que dizer para ele acordar. */
    val call get() = if (nameTaught) name else "Hey Jarvis"

    var skin: Skin
        get() = prefs.getString("skin", null)?.let { name -> Skin.entries.find { it.name == name } } ?: Skin.FUTURIST
        set(value) = prefs.edit().putString("skin", value.name).apply()

    /** Cor escolhida para o anel deste tema, antes do ajuste de contraste. */
    var color: Int
        get() = prefs.getInt(colorKey(), skin.defaultColor)
        set(value) = prefs.edit().putInt(colorKey(), value).apply()

    private fun colorKey() = if (skin == Skin.FUTURIST) "color" else "color_${skin.name}"

    /** Voz deste tema; nulo usa a voz do celular, também quando nenhuma foi baixada. */
    var voice: Voice?
        get() = when (val name = prefs.getString("voice_${skin.name}", null)) {
            PHONE -> null
            else -> Voice.pick(name) { it.installed(app) }
        }
        set(value) = prefs.edit().putString("voice_${skin.name}", value?.name ?: PHONE).apply()

    /** Velocidade da fala neste tema; 1 é a normal. */
    var speed: Float
        get() = prefs.getFloat("speed_${skin.name}", 1f)
        set(value) = prefs.edit().putFloat("speed_${skin.name}", value).apply()

    var setupDone: Boolean
        get() = prefs.getBoolean("setupDone", false)
        set(value) = prefs.edit().putBoolean("setupDone", value).apply()

    /** No consultório começa desligado, para não guardar nada de pacientes sem a pessoa querer. */
    var keepHistory: Boolean
        get() = prefs.getBoolean("keepHistory", skin != Skin.CLINIC)
        set(value) = prefs.edit().putBoolean("keepHistory", value).apply()

    /** Guarda no celular o que toca no Spotify, para tocar quando a pessoa pedir. */
    var learnMusic: Boolean
        get() = prefs.getBoolean("learnMusic", true)
        set(value) = prefs.edit().putBoolean("learnMusic", value).apply()

    /** Atende música, hora e data com a tela bloqueada. */
    var answerLocked: Boolean
        get() = prefs.getBoolean("answerLocked", true)
        set(value) = prefs.edit().putBoolean("answerLocked", value).apply()

    /** Marca compromissos com a tela bloqueada, sempre com confirmação por voz. */
    var scheduleLocked: Boolean
        get() = prefs.getBoolean("scheduleLocked", true)
        set(value) = prefs.edit().putBoolean("scheduleLocked", value).apply()

    /** Marca, consulta e desliga o que toca no relógio com a tela bloqueada. Cancelar o que ainda vai tocar pede desbloqueio. */
    var clockLocked: Boolean
        get() = prefs.getBoolean("clockLocked", true)
        set(value) = prefs.edit().putBoolean("clockLocked", value).apply()

    /** Lê a agenda em voz alta com a tela bloqueada. */
    var readAgendaLocked: Boolean
        get() = prefs.getBoolean("readAgendaLocked", false)
        set(value) = prefs.edit().putBoolean("readAgendaLocked", value).apply()

    /** Anota com a tela bloqueada. Abrir e apagar sempre pedem desbloqueio. */
    var writeNotesLocked: Boolean
        get() = prefs.getBoolean("writeNotesLocked", true)
        set(value) = prefs.edit().putBoolean("writeNotesLocked", value).apply()

    /** Lê as notas em voz alta com a tela bloqueada. */
    var readNotesLocked: Boolean
        get() = prefs.getBoolean("readNotesLocked", false)
        set(value) = prefs.edit().putBoolean("readNotesLocked", value).apply()

    /** O modelo que respondeu à última pesquisa, usado até [researchUntil] para não repetir tentativas que falham. */
    var researchWay: Research.Way?
        get() = prefs.getString("researchWay", null)?.split('|')?.takeIf { it.size == 2 }?.let { Research.Way(it[0], it[1] == "true") }
        set(value) = prefs.edit().putString("researchWay", value?.let { "${it.model}|${it.search}" }).apply()

    var researchUntil: Long
        get() = prefs.getLong("researchUntil", 0)
        set(value) = prefs.edit().putLong("researchUntil", value).apply()

    /** Agenda onde marcar; -1 usa a principal. */
    var calendarId: Long
        get() = prefs.getLong("calendarId", -1)
        set(value) = prefs.edit().putLong("calendarId", value).apply()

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

    private companion object {
        const val PHONE = "celular"
    }
}
