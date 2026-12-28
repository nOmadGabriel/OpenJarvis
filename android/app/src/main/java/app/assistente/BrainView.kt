package app.assistente

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import app.assistente.SceneStage.Act
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** O cérebro no consultório: cochila no divã, anota no bloquinho e junta as peças até a lâmpada acender. */
@SuppressLint("ViewConstructor")
class BrainView(ui: Ui) : SceneView(ui, Pose(-52f, 24f, 1f, lid = 1f, pupil = 5f, turn = -34f), 0.28f) {
    private val net = Path().apply {
        for ((a, b) in LINKS) {
            moveTo(NEURONS[a].first, NEURONS[a].second)
            lineTo(NEURONS[b].first, NEURONS[b].second)
        }
    }

    override val lines = listOf(Line(-54f, 23f, 0xFF5A3FB8.toInt()), Line(-20f, 19f, INK), Line(10f, 16f, 0xFF1D6662.toInt()))
    override val covers = intArrayOf(CORAL, TEAL, YELLOW, VIOLET)
    override val ingredients = listOf("peca", "peca", "peca")
    override val tickColor = TEAL
    override val smokeColors = intArrayOf(Color.WHITE, 0xFFD9CCF5.toInt(), 0xFFFFDBE1.toInt())

    // Sobre os móveis, a cena transparente pareceria um fantasma: só o anel se apaga.
    override val resting = 1f

    override fun goal(): Pose = when (stage.act) {
        Act.SLEEP -> Pose(-52f, 24f, 1f, lid = 1f, lookY = 2f, pupil = 5f, turn = -34f)
        Act.LISTEN -> Pose(
            4f, 24f, 1.12f, wide = if (age in 0.2f..0.9f) 1.3f else 1.12f,
            tilt = 5 * sin(age * 1.1f), pupil = 6 + level * 1.5f,
        )
        Act.TALK -> Pose(4f, 24f, 1.1f, wide = 1.05f, tilt = 4 * sin(now * 1.7f), pupil = 6.5f)
        Act.BOARD -> if (age > SceneStage.PERCH_AT) {
            Pose(100f, 31f, 0.7f)
        } else {
            val (x, y) = tip()
            Pose(x + 45, y + 32, 0.74f, lid = 0.1f, lookX = -4f, lookY = -2f, tilt = -5f)
        }
        Act.BOOKS -> Pose(-62f, 21f, 0.98f, lid = 0.2f, lookX = 4 * sin(age * 5), lookY = 4.5f, tilt = 3 * sin(age * 2))
        Act.CAULDRON -> {
            val fright = fright()
            val watching = sinceBoom < 1.1f
            Pose(
                -62f, 26f, 1f, wide = if (fright) 1.25f else 1.05f,
                lookX = if (watching) 4.5f else 0f, lookY = if (watching) 1.5f else 0f,
                tilt = if (fright) -10f else if (watching) 5f else 3 * sin(now * 2), pupil = if (fright) 4.5f else 6.5f,
            )
        }
    }

    private fun fright() = sinceBoom in 0f..0.8f

    override fun scene(canvas: Canvas) {
        ring(canvas)
        sketch(canvas, "diva")
        if (stage.act == Act.SLEEP) sketch(canvas, "almofada")
        layer(canvas, boardShown) { board(canvas) }
        layer(canvas, deskShown) { sketch(canvas, "mesa") }
        if (stage.act == Act.BOOKS) books(canvas)
        layer(canvas, answerShown) { bulb(canvas) }
        brain(canvas)
        if (stage.act == Act.BOOKS) openBook(canvas)
        if (stage.act == Act.CAULDRON) {
            throwing(canvas)
            explosion(canvas, LIGHT)
            confetti(canvas)
        }
        if (stage.act == Act.SLEEP) snore(canvas, -18f, -48f, 0xFF5A3FB8.toInt())
    }

    /** O anel, com uma rede de neurônios que dispara quando ele ouve ou pensa. */
    private fun ring(canvas: Canvas) {
        dot(canvas, 0f, 0f, 131f, PAPER)
        val glow = if (status.running) 1f else 0.4f
        if (status.running) halo(canvas)
        line(canvas, net, 2f, fade(ui.accent, 0.35f * glow))
        NEURONS.forEachIndexed { i, (x, y) ->
            val fire = if (stage.act == Act.LISTEN) level * 6 * abs(sin(i * 1.9f + now * 3)) else 0.8f * sin(now * 1.5f + i)
            dot(canvas, x, y, 3.5f + fire, fade(ui.accent, glow))
        }
        val busy = when (stage.act) {
            Act.SLEEP -> if (status.running) 0.15f else 0f
            Act.LISTEN -> 0.4f + level
            else -> 0.6f
        }
        LINKS.forEachIndexed { i, (a, b) ->
            if (abs(sin(i * 7.3f + floor(now * 0.7f + i * 0.37f))) >= busy) return@forEachIndexed
            val p = part(now * (0.5f + i % 4 * 0.12f) + i * 0.37f)
            val (fromX, fromY) = NEURONS[a]
            val (toX, toY) = NEURONS[b]
            dot(canvas, fromX + (toX - fromX) * p, fromY + (toY - fromY) * p, 3.8f * sin(p * PI.toFloat()), RAY)
        }
        val radius = 131 * (1 + level * 0.04f)
        circle(canvas, radius, 16f, fade(ui.accent, 0.22f))
        circle(canvas, radius, 8f, fade(ui.accent, glow))
        circle(canvas, radius, 2f, fade(Color.WHITE, 0.8f))
    }

    /** A lâmpada recebe as peças e acende na hora da resposta. */
    private fun bulb(canvas: Canvas) {
        val lit = if (stage.act == Act.CAULDRON) (sinceBoom / 0.15f).coerceIn(0f, 1f) else 0f
        val shake = if (sinceBoom > -0.4f && sinceBoom < 0.3f) 3 * sin(age * 60) else 0f
        at(canvas, 80 + shake, 40f, 0f, 0.94f, if (sinceBoom > 0 && sinceBoom < 0.25f) 0.85f else 0.94f) {
            if (lit > 0) {
                dot(canvas, 0f, -16f, 58 + 10 * level + 3 * sin(now * 3), fade(LIGHT, lit * 0.35f))
                shape.rewind()
                repeat(9) { i ->
                    val angle = -PI.toFloat() / 2 + (i - 4) * 0.42f
                    val from = 54 + 3 * sin(now * 4 + i)
                    val to = from + lit * (9 + 12 * level)
                    shape.moveTo(from * cos(angle), -16 + from * sin(angle))
                    shape.lineTo(to * cos(angle), -16 + to * sin(angle))
                }
                line(canvas, shape, 5f, RAY)
            }
            sketch(canvas, "lampada")
            layer(canvas, lit * (0.75f + 0.25f * sin(now * 5))) { sketch(canvas, "lampada-luz") }
            layer(canvas, 1 - 0.55f * lit) {
                stage.throws.forEachIndexed { i, start ->
                    if (age < start + THROW_SECONDS) return@forEachIndexed
                    val (x, y, turn) = PLACES[i]
                    at(canvas, x, y, turn, 0.72f) { sketch(canvas, "peca", covers[i]) }
                }
            }
            sketch(canvas, "lampada-base")
        }
    }

    private fun confetti(canvas: Canvas) {
        if (!moving || sinceBoom <= 0) return
        repeat(20) { i ->
            val p = sinceBoom / (1.2f + i % 3 * 0.25f)
            if (p >= 1) return@repeat
            val angle = i * 0.33f - PI.toFloat()
            val reach = sqrt(p)
            at(
                canvas, 80 + cos(angle) * 112 * reach, 14 + sin(angle) * 104 * reach + 90 * p * p,
                400 * p + i * 40, 1.1f, 0.4f + abs(cos(p * 14 + i)),
            ) {
                shape.rewind()
                shape.addRect(-4f, -2.5f, 4f, 2.5f, Path.Direction.CW)
                fill(canvas, shape, fade(covers[i % covers.size], 1 - p * p))
            }
        }
    }

    private fun brain(canvas: Canvas) {
        val act = stage.act
        val asleep = act == Act.SLEEP
        val pen = act == Act.BOARD && age > 0.3f && age < SceneStage.PERCH_AT
        val notes = act == Act.LISTEN && age > 0.8f
        val tossing = tossing()
        at(canvas, pose.x + shiftX(), pose.y + shiftY(4f), pose.turn, pose.scale) {
            // Sentado, balança os pés; deitado, estica as pernas no divã.
            at(canvas, -13f, 18f, if (asleep) -42f else 7 * sin(now * 2.2f)) { sketch(canvas, "perna") }
            at(canvas, 13f, 18f, if (asleep) -34f else -7 * sin(now * 2.2f + 0.6f)) { sketch(canvas, "perna") }
            if (flying && act == Act.BOARD) sketch(canvas, "nuvem")
            face(canvas)
            if (!pen && !notes && !asleep) sketch(canvas, "braco-esquerdo")
            if (!tossing && !notes) sketch(canvas, "braco-direito")
            if (pen) sketch(canvas, "braco-caneta")
            if (tossing) at(canvas, 40f, 2f, toss()) { sketch(canvas, "braco-joga") }
            if (notes) {
                sketch(canvas, "bloco")
                at(canvas, 3 * sin(now * 9), 2 * sin(now * 5)) { sketch(canvas, "lapis") }
            }
        }
    }

    private fun face(canvas: Canvas) {
        val breath = breath()
        val nod = nod()
        at(canvas, 0f, 6 * nod, pose.tilt, 1f, 1 - 0.05f * nod) {
            at(canvas, 0f, -22 * breath, 0f, 1 + breath * 0.6f, 1 + breath) { sketch(canvas, "cerebro") }
            val lid = lid()
            for (side in intArrayOf(-14, 14)) at(canvas, side.toFloat(), -12f) {
                eye(canvas, lid, Color.WHITE, INK, 0xFFE27F93.toInt(), INK)
            }
            val gasp = if (fright()) 1f else 0f
            val wide = if (stage.act == Act.SLEEP) 4f else 7 - 2 * gasp
            val low = 9 + 9 * max(mouth(), gasp)
            shape.rewind()
            shape.moveTo(-wide, 5f)
            shape.quadTo(0f, 9 - 6 * gasp, wide, 5f)
            shape.quadTo(wide, low, 0f, low)
            shape.quadTo(-wide, low, -wide, 5f)
            shape.close()
            fill(canvas, shape, 0xFF8C2F4A.toInt())
            line(canvas, shape, 2.5f, INK)
            val glasses = when (stage.act) {
                Act.BOOKS -> min(1f, age * 3)
                Act.LISTEN -> ((age - 0.8f) * 4).coerceIn(0f, 1f)
                else -> 0f
            }
            // Os óculos descem até o rosto.
            if (glasses > 0) at(canvas, 0f, -14 * (1 - glasses)) { sketch(canvas, "oculos") }
        }
    }

    companion object {
        const val INK = 0xFF2B2440.toInt()
        private const val PAPER = 0xFFFFFAF4.toInt()
        private const val CORAL = 0xFFEF6F6C.toInt()
        private const val TEAL = 0xFF2F8F8A.toInt()
        private const val YELLOW = 0xFFF2B84B.toInt()
        private const val VIOLET = 0xFF6B4FD3.toInt()
        private const val LIGHT = 0xFFFFD44D.toInt()
        private const val RAY = 0xFFF2A01E.toInt()

        /** Onde cada peça para dentro da lâmpada. */
        private val PLACES = listOf(Triple(-13f, -2f, 0f), Triple(12f, -10f, 90f), Triple(4f, -30f, -20f))

        private val NEURONS = around(112f, 10, 0.2f) + around(74f, 7, 0.5f) + around(34f, 3, 0f)

        /** Cada neurônio se liga aos três mais próximos. */
        private val LINKS = NEURONS.indices.flatMap { a ->
            NEURONS.indices.sortedBy { b -> hypot(NEURONS[a].first - NEURONS[b].first, NEURONS[a].second - NEURONS[b].second) }
                .drop(1).take(3).map { b -> min(a, b) to max(a, b) }
        }.distinct()

        private fun around(radius: Float, count: Int, start: Float) = List(count) { i ->
            val angle = start + i * 2 * PI.toFloat() / count
            radius * sin(angle) to -radius * cos(angle)
        }
    }
}
