package app.assistente

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Desenho feito de traços, lido de um arquivo de texto e pintado em qualquer tamanho sem perder nitidez. */
class Sketch private constructor(private val strokes: List<Stroke>) {
    /** [color] nulo usa a cor do tema ou a cor pedida, conforme [special]. */
    private class Stroke(val path: Path, val width: Float?, val color: Int?, val special: String)

    fun draw(canvas: Canvas, paint: Paint, accent: Int, color: Int = accent) {
        for (stroke in strokes) {
            paint.style = if (stroke.width == null) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = stroke.width ?: 0f
            paint.color = stroke.color ?: if (stroke.special == "accent") accent else color
            canvas.drawPath(stroke.path, paint)
        }
    }

    /** Um passo do traçado: letra do comando e coordenadas já absolutas. */
    data class Step(val command: Char, val points: List<Float>)

    companion object {
        private val TOKEN = Regex("[MLQCZ]|-?[0-9]+(?:\\.[0-9]+)?")
        private val SIZE = mapOf('M' to 2, 'L' to 2, 'Q' to 4, 'C' to 6, 'Z' to 0)

        fun load(context: Context, asset: String): Map<String, Sketch> =
            read(context.assets.open(asset).bufferedReader().use { it.readLines() })
                .mapValues { (_, lines) -> Sketch(lines.map(::stroke)) }

        /** Separa as linhas de cada desenho pelo nome depois de "@". */
        fun read(lines: List<String>): Map<String, List<String>> {
            val all = LinkedHashMap<String, MutableList<String>>()
            for (line in lines) when {
                line.isBlank() || line.startsWith("#") -> Unit
                line.startsWith("@") -> all[line.drop(1)] = mutableListOf()
                else -> all.values.last() += line
            }
            return all
        }

        fun steps(data: String): List<Step> {
            val tokens = TOKEN.findAll(data).map { it.value }.toList()
            val steps = mutableListOf<Step>()
            var at = 0
            while (at < tokens.size) {
                val command = tokens[at++].single()
                val size = SIZE.getValue(command)
                steps += Step(command, tokens.subList(at, at + size).map(String::toFloat))
                at += size
            }
            return steps
        }

        /** Cor "#rrggbb" ou "#rrggbb/opacidade"; nulo para as cores escolhidas na hora. */
        fun color(text: String): Int? {
            if (!text.startsWith("#")) return null
            val (rgb, alpha) = text.drop(1).split('/') + "1"
            return (alpha.toFloat() * 255 + 0.5f).toInt() shl 24 or rgb.toInt(16)
        }

        fun path(data: String) = Path().apply {
            for ((command, p) in steps(data)) when (command) {
                'M' -> moveTo(p[0], p[1])
                'L' -> lineTo(p[0], p[1])
                'Q' -> quadTo(p[0], p[1], p[2], p[3])
                'C' -> cubicTo(p[0], p[1], p[2], p[3], p[4], p[5])
                else -> close()
            }
        }

        private fun stroke(line: String): Stroke {
            val parts = line.split(' ', limit = if (line.startsWith("line")) 4 else 3)
            val width = if (parts[0] == "line") parts[2].toFloat() else null
            return Stroke(path(parts.last()), width, color(parts[1]), parts[1])
        }
    }
}
