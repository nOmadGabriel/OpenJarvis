package app.assistente

/** Escreve por extenso números, horas, datas e valores, porque as vozes do app leem melhor palavras. */
object Numbers {
    private val UNITS = listOf(
        "zero", "um", "dois", "três", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze", "treze",
        "quatorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove",
    )
    private val TENS = listOf("", "", "vinte", "trinta", "quarenta", "cinquenta", "sessenta", "setenta", "oitenta", "noventa")
    private val HUNDREDS = listOf(
        "", "cento", "duzentos", "trezentos", "quatrocentos", "quinhentos", "seiscentos", "setecentos", "oitocentos", "novecentos",
    )
    private val ORDINALS = listOf("", "primeir", "segund", "terceir", "quart", "quint", "sext", "sétim", "oitav", "non", "décim")
    private val MONTHS = listOf(
        "janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro",
    )
    private val MEASURES = mapOf(
        "km/h" to "quilômetros por hora", "km²" to "quilômetros quadrados", "m²" to "metros quadrados", "m/s" to "metros por segundo", "km/s" to "quilômetros por segundo",
        "km" to "quilômetros", "kg" to "quilos", "cm" to "centímetros", "mm" to "milímetros", "nm" to "nanômetros",
        "ml" to "mililitros", "m" to "metros", "g" to "gramas", "°C" to "graus Celsius", "ºC" to "graus Celsius", "%" to "por cento",
    )

    /** Palavras terminadas em "a" que não pedem "uma" nem "duas" antes: masculinas ou de ligação. */
    private val MASCULINE = setOf(
        "dia", "problema", "sistema", "programa", "tema", "planeta", "mapa", "poema", "grama", "quilograma", "cinema", "atleta",
        "milhão", "milhõe", "bilhão", "bilhõe", "a", "à", "da", "na", "pela", "para", "era", "nada", "ma", "apena", "ainda", "agora",
    )
    private const val NUMBER = "\\d{1,3}(?:\\.\\d{3})+(?:,\\d+)?|\\d+(?:,\\d+)?"

    fun words(value: Long, feminine: Boolean = false): String = when {
        value < 20 -> UNITS[value.toInt()].let { if (feminine) it.feminine() else it }
        value < 100 -> join(TENS[(value / 10).toInt()], value % 10, feminine)
        value == 100L -> "cem"
        value < 1000 -> join(HUNDREDS[(value / 100).toInt()].let { if (feminine) it.replace("os", "as") else it }, value % 100, feminine)
        else -> {
            val (size, one, many) = when {
                value < 1_000_000 -> Triple(1_000L, "mil", "mil")
                value < 1_000_000_000 -> Triple(1_000_000L, "milhão", "milhões")
                else -> Triple(1_000_000_000L, "bilhão", "bilhões")
            }
            val top = value / size
            val rest = value % size
            val head = when {
                size == 1_000L && top == 1L -> one
                size == 1_000L -> "${words(top, feminine)} $many"
                else -> "${words(top)} ${if (top == 1L) one else many}"
            }
            // "Mil e quinhentos", "mil e vinte", mas "mil quinhentos e vinte". O mesmo vale para os milhares depois do milhão.
            val group = if (rest >= 1000 && rest % 1000 == 0L) rest / 1000 else rest
            val link = if (group < 100 || group < 1000 && group % 100 == 0L) " e " else " "
            if (rest == 0L) head else head + link + words(rest, feminine)
        }
    }

    private fun join(head: String, rest: Long, feminine: Boolean) = if (rest == 0L) head else "$head e ${words(rest, feminine)}"

    private fun String.feminine() = when (this) {
        "um" -> "uma"
        "dois" -> "duas"
        else -> this
    }

    /** Troca por palavras tudo o que tem algarismos. */
    fun spell(text: String): String {
        var out = text
        fun swap(pattern: String, change: (MatchResult) -> String?) {
            out = Regex(pattern).replace(out) { change(it) ?: it.value }
        }
        swap("\\b(\\d{1,2}):(\\d{2})(?::\\d{2})?\\b") { time(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
        swap("\\b(\\d{1,2})\\s?h(?:oras?)?\\s?(\\d{2})?(?:\\s?min)?\\b") {
            time(it.groupValues[1].toInt(), it.groupValues[2].toIntOrNull() ?: 0)
        }
        swap("\\b(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}))?\\b") { date(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3]) }
        swap("(R\\$|US\\$|\\$|€)\\s?($NUMBER)( (?:mil|milhão|milhões|bilhão|bilhões)\\b)?") {
            money(it.groupValues[1], it.groupValues[2], it.groupValues[3])
        }
        swap("\\b1º (?=de )") { "primeiro " }
        swap("\\b(\\d{1,4})\\s?([ºª°])(?![CF])") {
            val value = it.groupValues[1].toInt()
            val end = if (it.groupValues[2] == "ª") "a" else "o"
            when {
                it.groupValues[2] == "°" -> "${words(value.toLong())} graus"
                value in 1..10 -> ORDINALS[value] + end
                else -> words(value.toLong(), end == "a")
            }
        }
        swap("(?i)\\b(séculos?) ([IVX]{1,5})\\b(?: e ([IVX]{1,5})\\b)?") {
            val (_, name, first, second) = it.groupValues
            val last = if (second.isEmpty()) "" else " e ${words(roman(second))}"
            "$name ${words(roman(first))}$last"
        }
        val units = MEASURES.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        swap("(?<![\\p{L}\\d])($NUMBER)\\s?($units)(?![\\p{L}\\d²/])") {
            number(it.groupValues[1], false) + " " + MEASURES.getValue(it.groupValues[2])
        }
        swap("(?<=\\d)\\s?[-–](?=\\d)") { " a " }
        swap("($NUMBER)(?=( \\p{L}+)?)") {
            val next = it.groupValues[2].trim().lowercase()
            val feminine = next.removeSuffix("s") !in MASCULINE && Regex(".*(as?|ões|ção|são|ades?)").matches(next)
            val before = out.getOrNull(it.range.first - 1)
            val after = out.getOrNull(it.range.last + 1)
            // Siglas como "COVID19" e "H2O" ficam separadas.
            (if (before?.isLetter() == true) " " else "") + number(it.groupValues[1], feminine) + (if (after?.isLetter() == true) " " else "")
        }
        return out
    }

    private fun number(value: String, feminine: Boolean): String {
        val (whole, part) = (value.replace(".", "") + ",").split(",")
        val head = if (whole.length > 12 || whole.length > 1 && whole[0] == '0') digits(whole) else words(whole.toLong(), feminine)
        return when {
            part.isEmpty() -> head
            part.length > 2 || part[0] == '0' -> "$head vírgula ${digits(part)}"
            else -> "$head vírgula ${words(part.toLong())}"
        }
    }

    private fun digits(value: String) = value.map { UNITS[it - '0'] }.joinToString(" ")

    private fun time(hour: Int, minute: Int): String? {
        if (hour > 24 || minute > 59) return null
        val name = words(hour.toLong(), feminine = true)
        return if (minute == 0) "$name ${if (hour < 2) "hora" else "horas"}" else "$name e ${words(minute.toLong())}"
    }

    private fun date(day: Int, month: Int, year: String): String? {
        if (day !in 1..31 || month !in 1..12) return null
        val end = if (year.isEmpty()) "" else " de ${words(year.toLong())}"
        return "${if (day == 1) "primeiro" else words(day.toLong())} de ${MONTHS[month - 1]}$end"
    }

    private fun money(sign: String, value: String, scale: String): String {
        val (one, many) = when (sign) {
            "R$" -> "real" to "reais"
            "€" -> "euro" to "euros"
            else -> "dólar" to "dólares"
        }
        val coin = if (scale.isBlank() || scale.trim() == "mil") many else "de $many"
        if (scale.isNotEmpty()) return "${number(value, false)}$scale $coin"
        val (whole, cents) = (value.replace(".", "") + ",").split(",")
        val amount = whole.toLongOrNull() ?: return "${number(value, false)} $many"
        val part = cents.padEnd(2, '0').take(2).toLong()
        val main = "${words(amount)} ${if (amount == 1L) one else many}"
        val small = "${words(part)} ${if (part == 1L) "centavo" else "centavos"}"
        return if (part == 0L) main else if (amount == 0L) small else "$main e $small"
    }

    private fun roman(text: String): Long {
        val values = text.uppercase().map { mapOf('I' to 1L, 'V' to 5L, 'X' to 10L).getValue(it) }
        return values.mapIndexed { i, v -> if (i + 1 < values.size && values[i + 1] > v) -v else v }.sum()
    }
}
