package app.assistente

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import app.assistente.SceneStage.Act
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A coruja no galho: escreve com a varinha e prepara a resposta no caldeirão. */
@SuppressLint("ViewConstructor")
class OwlView(ui: Ui) : SceneView(ui, Pose(-4f, -1f, 1.08f, lid = 1f, tilt = 13f, pupil = 5f), 0.42f) {
    private val web = Path().also { weave(it, 0f, 0f) }
    private val thread = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f
        color = 0xFFDBE6CC.toInt()
    }

    override val lines = listOf(Line(-50f, 32f, CHALK), Line(-18f, 23f, CHALK), Line(10f, 19f, CHALK))
    override val covers = intArrayOf(0xFFA5453C.toInt(), 0xFF3F7A78.toInt(), 0xFFB58A3C.toInt(), 0xFF6D4A86.toInt())
    override val ingredients = listOf("cogumelo", "erva", "estrela")
    override val tickColor = ui.accent
    override val smokeColors = intArrayOf(0xFFE9F7CF.toInt(), 0xFFCFEAA0.toInt(), 0xFFF7FFE6.toInt())

    override fun goal(): Pose = when (stage.act) {
        Act.SLEEP -> Pose(-4f, -1f, 1.08f, lid = 1f, lookY = 2f, tilt = 13f, pupil = 5f)
        Act.LISTEN -> Pose(
            -4f, -4f, 1.14f, wide = if (age in 0.2f..0.9f) 1.34f else 1.2f,
            tilt = 5 * sin(age * 1.1f), pupil = 6.5f + level * 1.5f,
        )
        Act.TALK -> Pose(-4f, -1f, 1.1f, wide = 1.08f, tilt = 4 * sin(now * 1.7f), pupil = 6.5f)
        Act.BOARD -> if (age > SceneStage.PERCH_AT) {
            Pose(92f, 21f, 0.74f)
        } else {
            val (x, y) = tip()
            Pose(x + 46, y + 33, 0.74f, lid = 0.15f, lookX = -4f, lookY = -2f, tilt = -7f)
        }
        Act.BOOKS -> Pose(-66f, 7f, 0.95f, lid = 0.25f, lookX = 4 * sin(age * 5), lookY = 4.5f, tilt = 3 * sin(age * 2))
        Act.CAULDRON -> {
            val fright = sinceBoom in 0f..0.8f
            val watching = sinceBoom < 1.1f
            Pose(
                -66f, 7f, 0.95f, wide = if (fright) 1.35f else 1.05f,
                lookX = if (watching) 4.5f else 0f, lookY = if (watching) 1.5f else 0f,
                tilt = if (fright) -12f else if (watching) 6f else 3 * sin(now * 2), pupil = if (fright) 4.5f else 6.5f,
            )
        }
    }

    override fun scene(canvas: Canvas) {
        ring(canvas)
        branch(canvas)
        layer(canvas, boardShown) { board(canvas) }
        layer(canvas, deskShown) { sketch(canvas, "mesa") }
        if (stage.act == Act.BOOKS) books(canvas)
        layer(canvas, answerShown) { cauldron(canvas) }
        owl(canvas)
        if (stage.act == Act.BOOKS) openBook(canvas)
        if (stage.act == Act.BOARD && writing()) sparks(canvas)
        if (stage.act == Act.CAULDRON) {
            throwing(canvas)
            explosion(canvas, 0xFFFFF6C4.toInt())
            embers(canvas)
        }
        if (stage.act == Act.SLEEP) snore(canvas, 36f, -50f, CHALK)
    }

    private fun ring(canvas: Canvas) {
        dot(canvas, 0f, 0f, 131f, fade(0xFF0B1510.toInt(), 0.72f))
        halo(canvas)
        if (stage.act == Act.LISTEN) weave(web, level, now)
        line(canvas, web, 1.5f, fade(ui.accent, 0.5f))
        if (stage.act == Act.LISTEN) {
            repeat(24) { i ->
                val (x, y) = knot(if (i < 12) 96f else 114f, i % 12f, if (i < 12) 4 else 5, level, now)
                dot(canvas, x, y, 1.8f + level * 5 * abs(sin(i * 1.9f + now * 3)), 0xFFF4FFD9.toInt())
            }
        }
        val radius = 131 * (1 + level * 0.04f)
        circle(canvas, radius, 16f, fade(ui.accent, 0.2f))
        circle(canvas, radius, 7f, ui.accent)
        circle(canvas, radius, 2f, fade(Color.WHITE, 0.9f))
    }

    private fun branch(canvas: Canvas) {
        sketch(canvas, "galho")
        val jump = if (stage.act == Act.LISTEN) hop() * 0.8f else 0f
        LEAVES.forEachIndexed { i, (x, y, turn) ->
            at(canvas, x, y, turn + 5 * sin(now * 1.2f + i) + jump) {
                sketch(canvas, "folha", if (i % 2 == 0) 0xFF7FAE4E.toInt() else 0xFF5F8F45.toInt())
            }
        }
        layer(canvas, 0.55f) { at(canvas, -152f, 86f) { sketch(canvas, "teia-canto") } }
        at(canvas, -66f, 6 * sin(now * 0.8f)) {
            canvas.drawLine(0f, 78f, 0f, 122f, thread)
            at(canvas, 0f, 130f, 180f, 0.42f) { sketch(canvas, "aranha") }
        }
    }

    private fun sparks(canvas: Canvas) {
        val (x, y) = tip()
        repeat(16) { i ->
            val life = part(now * (1.4f + i % 4 * 0.2f) + i * 0.29f)
            val angle = i * 2.4f
            dot(
                canvas, x + cos(angle) * life * 26, y + sin(angle) * life * 20 + life * life * 16,
                (1 - life) * if (i % 3 == 0) 6f else 3.6f, 0xFFFFF6C4.toInt(),
            )
        }
    }

    private fun cauldron(canvas: Canvas) {
        val shake = if (sinceBoom > -0.4f && sinceBoom < 0.3f) 3 * sin(age * 60) else 0f
        at(canvas, 80 + shake, 40f, 0f, 0.94f, if (sinceBoom > 0 && sinceBoom < 0.25f) 0.85f else 0.94f) {
            sketch(canvas, "caldeirao")
        }
        repeat(10) { i ->
            val life = part(now * (0.5f + i % 4 * 0.1f) + i * 0.29f)
            val radius = (3 + i % 3 * 2 + level * 3) * sin(min(1f, life * 1.15f) * PI.toFloat())
            dot(canvas, 80f + i * 13 % 56 - 28 + 4 * sin(now * 3 + i), 31 - life * (24 + level * 40), radius, ui.accent)
        }
    }

    private fun embers(canvas: Canvas) {
        if (!moving || sinceBoom <= 0) return
        repeat(16) { i ->
            val p = sinceBoom / (0.8f + i % 3 * 0.15f)
            if (p < 1) {
                val angle = i * 0.41f - PI.toFloat()
                dot(
                    canvas, 80 + cos(angle) * 118 * sqrt(p), 14 + sin(angle) * 104 * sqrt(p) + 60 * p * p,
                    (1 - p) * (3 + i % 3 * 1.6f), 0xFFFFF0A8.toInt(),
                )
            }
        }
    }

    private fun owl(canvas: Canvas) {
        val wand = stage.act == Act.BOARD && age > 0.3f && age < SceneStage.PERCH_AT
        val tossing = tossing()
        val breath = breath()
        val flap = 26 * sin(now * 15)
        at(canvas, pose.x + shiftX(), pose.y + shiftY(9f), 0f, pose.scale) {
            if (flying) {
                at(canvas, 24f, 0f, flap) { sketch(canvas, "asa") }
                if (!wand) at(canvas, -24f, 0f, -flap, -1f, 1f) { sketch(canvas, "asa") }
            }
            sketch(canvas, "cauda")
            at(canvas, 0f, -49 * breath, 0f, 1 + breath * 0.6f, 1 + breath) { sketch(canvas, "corpo") }
            if (!flying) sketch(canvas, "asa-esquerda")
            if (!flying && !tossing) sketch(canvas, "asa-direita")
            head(canvas, breath)
            if (wand) {
                at(canvas, -20f, 2f, 38f, -1f, 1f) { sketch(canvas, "braco") }
                sketch(canvas, "varinha")
            }
            if (tossing) {
                at(canvas, 20f, 4f, toss()) { sketch(canvas, "braco") }
            }
        }
    }

    private fun head(canvas: Canvas, breath: Float) {
        val asleep = stage.act == Act.SLEEP
        val nod = nod()
        val drop = if (asleep) 5 - 60 * breath else 0f
        at(canvas, if (asleep) 3f else 0f, drop + 7 * nod, pose.tilt, 1f, 1 - 0.05f * nod) {
            sketch(canvas, "cabeca")
            val lid = lid()
            for (side in intArrayOf(-14, 14)) at(canvas, side.toFloat(), -24f) {
                eye(canvas, lid, 0xFFF0A92E.toInt(), 0xFF1B1512.toInt(), 0xFF8A6040.toInt(), 0xFF3A2517.toInt())
            }
            at(canvas, 0f, 6 * mouth()) { sketch(canvas, "bico-baixo") }
            sketch(canvas, "bico")
        }
    }

    private companion object {
        const val CHALK = 0xFFF7F6E6.toInt()
        val LEAVES = listOf(
            Triple(76f, 28f, 12f), Triple(74f, 34f, -48f), Triple(102f, 62f, 70f),
            Triple(100f, 62f, 125f), Triple(-112f, 66f, -20f), Triple(-104f, 68f, 24f),
        )

        fun knot(radius: Float, index: Float, ring: Int, level: Float, time: Float): Pair<Float, Float> {
            val angle = index * PI.toFloat() / 6
            val reach = radius + level * 8 * sin(time * 16 + index * 2.6f + ring)
            return reach * sin(angle) to -reach * cos(angle)
        }

        /** Teia do anel, que treme com a voz. */
        fun weave(web: Path, level: Float, time: Float) {
            web.rewind()
            repeat(12) {
                val (x, y) = knot(131f, it.toFloat(), 0, 0f, 0f)
                web.moveTo(0f, 0f)
                web.lineTo(x, y)
            }
            floatArrayOf(22f, 40f, 58f, 76f, 96f, 114f).forEachIndexed { ring, radius ->
                val (startX, startY) = knot(radius, 0f, ring, level, time)
                web.moveTo(startX, startY)
                repeat(12) {
                    val (bendX, bendY) = knot(radius * 0.87f, it + 0.5f, ring, level, time)
                    val (x, y) = knot(radius, (it + 1f) % 12, ring, level, time)
                    web.quadTo(bendX, bendY, x, y)
                }
            }
        }
    }
}
