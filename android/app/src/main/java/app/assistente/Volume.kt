package app.assistente

import android.content.Context
import android.media.AudioManager
import kotlin.math.roundToInt

/** Pedido de volume, em porcentagem. Sem [level] nem [change], só pergunta como está. */
data class VolumeOrder(val sound: Sound = Sound.MEDIA, val level: Int? = null, val change: Int? = null) {
    enum class Sound(val stream: Int, val label: String) {
        MEDIA(AudioManager.STREAM_MUSIC, "Volume"),
        ALARM(AudioManager.STREAM_ALARM, "Volume do alarme"),
        RING(AudioManager.STREAM_RING, "Volume do toque"),
    }
}

/** Entende "aumenta o volume", "abaixa um pouco o som", "volume em 50%" e "mudo". */
object VolumeParser {
    private const val PLEASE = "(?:(?:hey|ei|oi|ok) )?(?:jarvis )?(?:por favor )?(?:voce )?(?:pode |quero (?:que voce )?)?"
    private const val UP = "aument(?:a|e|ar)|sob(?:e|a)|subir|suba|levant(?:a|e|ar)"
    private const val DOWN = "abaix(?:a|e|ar)|baix(?:a|e|ar)|diminu(?:i|a|ir)|reduz(?:a|ir)?|desc(?:e|a|er)"
    private const val PUT = "coloc(?:a|ar)|coloque|deix(?:a|e|ar)|bot(?:a|e|ar)|poe|ponha|por|ajust(?:a|e|ar)|mud(?:a|e|ar)|defin(?:e|a|ir)"
    private const val WHOSE = "( (?:do|da|de) (?:alarme|despertador|toque|campainha|chamadas?|musica|midia|spotify|celular|telefone))?"
    private const val THING = "(?:(?:o|a) )?(?:volume|som|musica)$WHOSE"
    private const val HOW = "(?: (um pouco(?: mais)?|um pouquinho|so um pouco|bastante|muito|bem mais|mais))?"
    private const val VALUE = "([a-z0-9]+(?: e [a-z]+)?)(?: por cento)?"

    private val turn = Regex("$PLEASE(?:($UP)|(?:$DOWN))$HOW $THING$HOW(?: (em|para|pra|ate|no|ao) (?:o )?$VALUE)?")
    private val louder = Regex("$PLEASE(?:(?:fal[ae]r?|toca|toque) )?(?:(um pouco|um pouquinho|bem|muito) )?mais (?:(alto)|baixo)")
    private val put = Regex("$PLEASE(?:(?:$PUT) )?(?:o )?(?:volume|som)$WHOSE(?: (?:em|para|pra|no|a|ao|na))?(?: (?:o )?$VALUE)")
    private val mute = Regex("$PLEASE(?:(?:(?:$PUT|fic(?:a|ar|que)) )?(?:(?:o )?(?:volume|som|celular)$WHOSE )?(?:no |em )?mudo|(?:tir(?:a|e|ar)|cort(?:a|e|ar)|deslig(?:a|ar)|desligue|zer(?:a|e|ar)|silenci(?:a|e|ar)) (?:o )?(?:volume|som)$WHOSE)")
    private val ask = Regex("$PLEASE(?:qual (?:e )?(?:o )?|como (?:esta|ta) (?:o )?|em quanto (?:esta|ta) o )volume$WHOSE(?: (?:atual|agora|esta|ta))?")

    fun parse(spoken: String): VolumeOrder? {
        val percent = '%' in spoken || "por cento" in spoken.lowercase()
        val text = AppointmentParser.fold(spoken).map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .trim().replace(Regex(" +"), " ").removeSuffix(" por favor").removeSuffix(" jarvis")
        ask.matchEntire(text)?.let { return VolumeOrder(sound(it.groupValues[1])) }
        mute.matchEntire(text)?.let { return VolumeOrder(sound(it.groupValues[1] + it.groupValues[2]), level = 0) }
        louder.matchEntire(text)?.let { return VolumeOrder(change = step(it.groupValues[1]) * if (it.groupValues[2].isEmpty()) -1 else 1) }
        turn.matchEntire(text)?.let { match ->
            val (up, before, whose, after, link, value) = match.destructured
            val sign = if (up.isEmpty()) -1 else 1
            if (value.isEmpty()) return VolumeOrder(sound(whose), change = sign * step(before + after))
            val amount = level(value, percent) ?: return null
            // "Aumenta em 20%" soma; "aumenta para 80%" e "aumenta ao máximo" dizem onde parar.
            val adds = link == "em" && value !in ENDS
            return if (adds) VolumeOrder(sound(whose), change = sign * amount) else VolumeOrder(sound(whose), level = amount)
        }
        put.matchEntire(text)?.let { match ->
            return VolumeOrder(sound(match.groupValues[1]), level = level(match.groupValues[2], percent) ?: return null)
        }
        return null
    }

    private fun sound(whose: String) = when {
        Regex("alarme|despertador").containsMatchIn(whose) -> VolumeOrder.Sound.ALARM
        Regex("toque|campainha|chamada").containsMatchIn(whose) -> VolumeOrder.Sound.RING
        else -> VolumeOrder.Sound.MEDIA
    }

    private fun step(how: String) = when {
        "um pouc" in how -> 7
        Regex("bastante|muito|bem").containsMatchIn(how) -> 30
        else -> 15
    }

    /** "Volume 5" costuma ser 5 de 10. */
    private fun level(value: String, percent: Boolean): Int? {
        ENDS[value]?.let { return it }
        val number = ClockParser.number(value) ?: return null
        return if (number in 1..10 && !percent) number * 10 else number.takeIf { it <= 100 }
    }

    private val ENDS = mapOf("maximo" to 100, "minimo" to 10, "meio" to 50, "metade" to 50, "talo" to 100, "cem" to 100)
}

/** Lê e muda o volume do Android. */
class VolumeControl(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)

    fun now(sound: VolumeOrder.Sound): Int =
        (audio.getStreamVolume(sound.stream) * 100f / audio.getStreamMaxVolume(sound.stream)).roundToInt()

    /** Falso se o Android recusou, como acontece com o toque no modo Não perturbe. */
    fun apply(order: VolumeOrder): Boolean {
        val stream = order.sound.stream
        val max = audio.getStreamMaxVolume(stream)
        val min = audio.getStreamMinVolume(stream)
        val before = audio.getStreamVolume(stream)
        val wanted = when {
            order.level != null -> (order.level * max / 100f).roundToInt().let { if (order.level > 0) maxOf(1, it) else it }
            order.change != null -> {
                // Todo pedido muda pelo menos um degrau, mas "abaixa" não chega ao mudo.
                val steps = (order.change * max / 100f).roundToInt()
                if (order.change > 0) before + maxOf(1, steps) else minOf(before, maxOf(1, before + minOf(-1, steps)))
            }
            else -> return true
        }.coerceIn(min, max)
        return runCatching { audio.setStreamVolume(stream, wanted, 0) }.isSuccess
    }
}
