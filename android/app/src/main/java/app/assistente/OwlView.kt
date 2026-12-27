package app.assistente

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import app.assistente.OwlStage.Act
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A coruja no galho: cochila, acorda para ouvir, folheia livros, escreve no quadro e prepara a resposta no caldeirão.
 * As medidas são as do desenho original, com o centro do anel no zero e 390 unidades de largura.
 */
@SuppressLint("ViewConstructor")
class OwlView(private val ui: Ui) : StageView(ui.context) {
    private class Pose(
        var x: Float, var y: Float, var scale: Float, var lid: Float = 0f, var wide: Float = 1f,
        var lookX: Float = 0f, var lookY: Float = 0f, var tilt: Float = 0f, var pupil: Float = 6f,
    )

    private val art = Sketch.load(context, "coruja.txt")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val chalk = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = ui.titleFont()
        color = 0xFFF7F6E6.toInt()
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, 190f, intArrayOf(fade(ui.accent, 0.42f), fade(ui.accent, 0.2f), fade(ui.accent, 0f)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
    }
    private val web = Path().also { weave(it, 0f, 0f) }
    private val shape = Path()

    private val stage = OwlStage()
    private var status = Status()
    private var pose = Pose(-4f, -1f, 1.08f, lid = 1f, tilt = 13f, pupil = 5f)
    private var now = seconds()
    private var level = 0.1f
    private var flying = false
    private var watching = false
    private var boardShown = 0f
    private var deskShown = 0f
    private var cauldronShown = 0f
    private var rows = emptyList<Row>()

    private class Row(val text: String, val baseline: Float, val size: Float, val width: Float)

    /** Fumaça desenhada por cima da tela toda; precisa ser redesenhada junto com a coruja. */
    var smoke: SmokeView? = null

    private val moving get() = ValueAnimator.areAnimatorsEnabled()
    private val age get() = if (moving) now - stage.since else STILL.getValue(stage.act)
    private val sinceBoom get() = if (stage.act == Act.CAULDRON) age - stage.boom else -1f

    override val busy get() = moving && stage.busy(seconds())
    override val reveal get() = if (stage.act == Act.CAULDRON) ease((sinceBoom - 0.3f) / 0.9f) else 1f

    /** Segundos desde a explosão, ou nulo sem fumaça. */
    val smokeAge get() = sinceBoom.takeIf { moving && it > 0 && it < OwlStage.SMOKE_SECONDS }

    private val frame = object : Runnable {
        override fun run() {
            advance()
            invalidate()
            schedule()
        }
    }

    override fun show(status: Status) {
        val before = this.status
        this.status = status
        now = seconds()
        if (stage.show(status, now)) {
            if (stage.act == Act.BOARD) rows = write(status.board)
            schedule()
            onReveal()
        }
        alpha = if (status.running) 1f else 0.55f
        if (before.running != status.running) schedule()
        if (!moving) {
            advance()
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        watch(windowVisibility == VISIBLE)
        schedule()
    }

    override fun onDetachedFromWindow() {
        watch(false)
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        watch(visibility == VISIBLE)
        schedule()
    }

    private fun watch(on: Boolean) {
        if (on == watching) return
        watching = on
        watchers += if (on) 1 else -1
    }

    private fun schedule() {
        removeCallbacks(frame)
        if (!moving || !isAttachedToWindow || windowVisibility != VISIBLE || !status.running) return
        val delay = when {
            flying || stage.act == Act.BOARD || stage.act == Act.CAULDRON && sinceBoom < OwlStage.SMOKE_SECONDS -> 16L
            stage.act == Act.SLEEP && !stage.busy(now) -> 66L
            else -> 33L
        }
        postDelayed(frame, delay)
    }

    // Movimento

    /** Aproxima a coruja da pose da cena atual. */
    private fun advance() {
        val time = seconds()
        val passed = (time - now).coerceIn(0f, 0.1f)
        val had = reveal
        now = time
        val talking = status.stage == Status.Stage.REPLYING
        val target = when {
            stage.act == Act.LISTEN -> Status.voice
            talking -> voice(now * 0.8f) * 0.5f
            else -> 0.12f + 0.1f * sin(now * 1.6f)
        }
        level += (target - level) * near(passed, if (target > level) 24f else 7.5f)
        if (stage.act == Act.LISTEN) weave(web, level, now)

        val goal = goal()
        val far = hypot(goal.x - pose.x, goal.y - pose.y)
        val writing = stage.act == Act.BOARD && age in OwlStage.WRITE_FROM..OwlStage.PERCH_AT
        if (!moving) {
            pose = goal
        } else {
            val travel = near(passed, if (writing) 20f else 5f)
            val turn = near(passed, 6.7f)
            pose.x += (goal.x - pose.x) * travel
            pose.y += (goal.y - pose.y) * travel
            pose.scale += (goal.scale - pose.scale) * turn
            pose.lid += (goal.lid - pose.lid) * near(passed, if (stage.act == Act.LISTEN) 15f else 6.7f)
            pose.wide += (goal.wide - pose.wide) * turn
            pose.lookX += (goal.lookX - pose.lookX) * turn
            pose.lookY += (goal.lookY - pose.lookY) * turn
            pose.tilt += (goal.tilt - pose.tilt) * turn
            pose.pupil += (goal.pupil - pose.pupil) * turn
        }
        flying = moving && (far > 12 || stage.act == Act.BOARD && age < OwlStage.PERCH_AT)
        val step = passed / 0.3f
        boardShown = approach(boardShown, stage.act == Act.BOARD, step)
        deskShown = approach(deskShown, stage.act == Act.BOOKS || stage.act == Act.CAULDRON, step)
        cauldronShown = approach(cauldronShown, stage.act == Act.CAULDRON, step)
        if (reveal != had) onReveal()
        smoke?.invalidate()
    }

    private fun approach(value: Float, on: Boolean, step: Float) = when {
        !moving -> if (on) 1f else 0f
        on -> min(1f, value + step)
        else -> max(0f, value - step)
    }

    private fun goal(): Pose = when (stage.act) {
        Act.SLEEP -> Pose(-4f, -1f, 1.08f, lid = 1f, lookY = 2f, tilt = 13f, pupil = 5f)
        Act.LISTEN -> Pose(
            -4f, -4f, 1.14f, wide = if (age in 0.2f..0.9f) 1.34f else 1.2f,
            tilt = 5 * sin(age * 1.1f), pupil = 6.5f + level * 1.5f,
        )
        Act.TALK -> Pose(-4f, -1f, 1.1f, wide = 1.08f, tilt = 4 * sin(now * 1.7f), pupil = 6.5f)
        Act.BOARD -> if (age > OwlStage.PERCH_AT) {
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

    /** Ponta da varinha, que é também onde o giz está. */
    private fun tip(): Pair<Float, Float> {
        val tick = tick()
        if (rows.isEmpty() || age > OwlStage.TICK_AT - 0.2f) {
            return if (tick < 0.35f) 56 + 34 * tick to -66 + 40 * tick else 68 + 34 * (tick - 0.35f) to -52 - 46 * (tick - 0.35f)
        }
        val i = floor((age - OwlStage.WRITE_FROM) / OwlStage.WRITE_LINE).toInt().coerceIn(0, rows.lastIndex)
        val done = written(i)
        val wiggle = if (writing()) 6 * sin(age * 23) else 0f
        return -84 + rows[i].width * done to rows[i].baseline - 7 + wiggle
    }

    private fun written(row: Int) =
        ((age - OwlStage.WRITE_FROM - row * OwlStage.WRITE_LINE) / (OwlStage.WRITE_LINE - 0.15f)).coerceIn(0f, 1f)

    private fun tick() = ((age - OwlStage.TICK_AT) / 0.4f).coerceIn(0f, 1f)

    private fun writing() = stage.act == Act.BOARD &&
        (rows.indices.any { written(it) > 0 && written(it) < 1 } || tick() > 0 && tick() < 1)

    /** Ajusta cada linha do quadro para caber na largura. */
    private fun write(lines: List<String>): List<Row> {
        val places = listOf(-50f to 32f, -18f to 23f, 10f to 19f)
        return lines.zip(places).map { (line, place) ->
            val (baseline, size) = place
            chalk.textSize = size
            while (chalk.measureText(line) > BOARD_WIDTH && chalk.textSize > size * 0.55f) chalk.textSize -= 0.5f
            val text = TextUtils.ellipsize(line, chalk, BOARD_WIDTH, TextUtils.TruncateAt.END).toString()
            Row(text, baseline, chalk.textSize, chalk.measureText(text))
        }
    }

    // Desenho

    override fun onDraw(canvas: Canvas) {
        val unit = min(width / 390f, height / 312f)
        canvas.save()
        canvas.translate(width / 2f, height / 2f - 9 * unit)
        canvas.scale(unit, unit)
        ring(canvas)
        branch(canvas)
        layer(canvas, boardShown) { board(canvas) }
        layer(canvas, deskShown) { sketch(canvas, "mesa") }
        if (stage.act == Act.BOOKS) books(canvas)
        layer(canvas, cauldronShown) { cauldron(canvas) }
        owl(canvas)
        if (stage.act == Act.BOOKS) openBook(canvas)
        if (stage.act == Act.BOARD && writing()) sparks(canvas)
        if (stage.act == Act.CAULDRON) {
            ingredients(canvas)
            explosion(canvas)
        }
        if (stage.act == Act.SLEEP) snore(canvas)
        canvas.restore()
    }

    private fun ring(canvas: Canvas) {
        dot(canvas, 0f, 0f, 131f, fade(0xFF0B1510.toInt(), 0.72f))
        canvas.save()
        canvas.scale(0.9f + level * 0.18f, 0.9f + level * 0.18f)
        canvas.drawCircle(0f, 0f, 190f, glow)
        canvas.restore()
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
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.3f
            paint.color = 0xFFDBE6CC.toInt()
            canvas.drawLine(0f, 78f, 0f, 122f, paint)
            at(canvas, 0f, 130f, 180f, 0.42f) { sketch(canvas, "aranha") }
        }
    }

    private fun board(canvas: Canvas) {
        sketch(canvas, "quadro")
        rows.forEachIndexed { i, row ->
            canvas.save()
            canvas.clipRect(-90f, row.baseline - row.size, -84 + (row.width + 2) * written(i), row.baseline + row.size * 0.45f)
            chalk.textSize = row.size
            canvas.drawText(row.text, -84f, row.baseline, chalk)
            canvas.restore()
        }
        val tick = tick()
        if (tick == 0f) return
        shape.rewind()
        shape.moveTo(56f, -66f)
        val down = min(1f, tick / 0.35f)
        shape.lineTo(56 + 12 * down, -66 + 14 * down)
        if (tick > 0.35f) {
            val up = (tick - 0.35f) / 0.65f
            shape.lineTo(68 + 22 * up, -52 - 30 * up)
        }
        line(canvas, shape, 7f, ui.accent)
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

    /** Livros fechados: os que chegam da estante, os que voam e a pilha na escrivaninha. */
    private fun books(canvas: Canvas) {
        val turn = floor((age - BOOK_FROM) / BOOK_SECONDS).toInt()
        // A pesquisa pode demorar: a pilha para de crescer e o livro novo cai no topo.
        for (i in max(0, turn - PILE)..max(0, turn + 1)) {
            val landing = age - BOOK_FROM - (i + 1) * BOOK_SECONDS + 0.15f
            val coming = age - BOOK_FROM - i * BOOK_SECONDS + 0.35f
            val side = if (i % 2 == 0) -4f else 7f
            when {
                landing > 0 -> {
                    val p = min(1f, landing / 0.75f)
                    val top = 80f - 14 * (i - max(0, turn - PILE)).coerceAtMost(PILE - 1)
                    at(canvas, -66 + (170 + side) * p, 40 + (top - 40) * p - 330 * p * (1 - p), 360 * p - side * 0.7f * p) {
                        sketch(canvas, "livro", COVERS[i % COVERS.size])
                    }
                }
                coming > 0 && coming < 0.67f -> {
                    val p = ease(coming / 0.67f)
                    at(canvas, 150 - 216 * p, -72 + 112 * p - 50 * p * (1 - p), -360 * (1 - p)) {
                        sketch(canvas, "livro", COVERS[i % COVERS.size])
                    }
                }
            }
        }
    }

    private fun openBook(canvas: Canvas) {
        if (age < BOOK_FROM) return
        val turn = floor((age - BOOK_FROM) / BOOK_SECONDS)
        val time = age - BOOK_FROM - turn * BOOK_SECONDS
        val open = ease((time - 0.3f) / 0.25f) * (1 - ease((time - 1.95f) / 0.15f))
        if (open < 0.05f) return
        at(canvas, -66f, 42 + 2 * sin(now * 3), 0f, 0.74f * open, 0.74f) {
            sketch(canvas, "livro-aberto", COVERS[turn.toInt() % COVERS.size])
            val angle = part(time * 2.1f) * PI.toFloat()
            val x = 47 * cos(angle)
            val y = -11 - 26 * sin(angle)
            shape.rewind()
            shape.moveTo(0f, -9f)
            shape.quadTo(x * 0.45f, y - 9, x, y)
            shape.lineTo(x, y + 45)
            shape.quadTo(x * 0.45f, y + 36, 0f, 36f)
            shape.close()
            fill(canvas, shape, 0xFFFFFAF0.toInt())
            line(canvas, shape, 1f, 0xFFCDBF98.toInt())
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

    private fun ingredients(canvas: Canvas) = stage.throws.forEachIndexed { i, start ->
        val p = (age - start) / THROW_SECONDS
        if (p > 0 && p < 1) {
            at(canvas, -26 + 106 * p, 4 + 28 * p - 138 * p * (1 - p), 300 * p, 0.95f) { sketch(canvas, INGREDIENTS[i]) }
        }
    }

    private fun explosion(canvas: Canvas) {
        val time = sinceBoom
        if (!moving || time <= 0) return
        val flash = time / 0.45f
        if (flash < 1) {
            shape.rewind()
            val size = 0.4f + 1.1f * sqrt(flash)
            repeat(24) { i ->
                val angle = i * PI.toFloat() / 12 + flash * 0.5f
                val reach = size * if (i % 2 == 0) 70 else 30
                if (i == 0) shape.moveTo(80 + reach * cos(angle), 14 + reach * sin(angle))
                else shape.lineTo(80 + reach * cos(angle), 14 + reach * sin(angle))
            }
            shape.close()
            fill(canvas, shape, fade(0xFFFFF6C4.toInt(), 1 - flash * flash))
        }
        repeat(12) { i ->
            val p = (time - i * 0.03f) / 1.9f
            if (p > 0 && p < 1) {
                val angle = -PI.toFloat() / 2 + (i - 5.5f) * 0.27f
                val reach = 92 * sqrt(p)
                dot(
                    canvas, 80 + reach * cos(angle) * 0.95f, 16 + reach * sin(angle) - 12 * p,
                    9 + 25 * sqrt(p) + i % 3 * 4, fade(SmokeView.COLORS[i % 3], 0.85f * (1 - p)),
                )
            }
        }
        repeat(16) { i ->
            val p = time / (0.8f + i % 3 * 0.15f)
            if (p < 1) {
                val angle = i * 0.41f - PI.toFloat()
                dot(
                    canvas, 80 + cos(angle) * 118 * sqrt(p), 14 + sin(angle) * 104 * sqrt(p) + 60 * p * p,
                    (1 - p) * (3 + i % 3 * 1.6f), 0xFFFFF0A8.toInt(),
                )
            }
        }
    }

    private fun snore(canvas: Canvas) {
        if (!status.running) return
        repeat(3) { i ->
            val life = part(now * 0.32f + i / 3f)
            chalk.textSize = 26 * (0.55f + life * 0.6f)
            chalk.alpha = (255 * sin(life * PI.toFloat()) * pose.lid.coerceIn(0f, 1f)).toInt()
            canvas.drawText("z", 36 + life * 34 + 5 * sin(life * 7), -50 - life * 56, chalk)
        }
        chalk.alpha = 255
    }

    private fun hop() = if (moving && age < 0.6f) -16 * sin(age / 0.6f * PI.toFloat()) else 0f

    private fun owl(canvas: Canvas) {
        val act = stage.act
        val wand = act == Act.BOARD && age > 0.3f && age < OwlStage.PERCH_AT
        val tossing = act == Act.CAULDRON && !flying && age > 0.2f && age < stage.throws.last() + 0.4f
        var y = pose.y
        if (act == Act.LISTEN) y += hop()
        if (flying) {
            y += 3 * sin(now * 9)
            if (act != Act.BOARD) y -= min(34f, hypot(goal().x - pose.x, goal().y - pose.y) * 0.3f)
        }
        val jolt = if (sinceBoom > 0 && sinceBoom < 0.5f) -7 * sin(sinceBoom / 0.5f * PI.toFloat()) else 0f
        val breath = if (act == Act.SLEEP) 0.03f * sin(now * 1.7f) else 0.012f * sin(now * 2.6f)
        val flap = 26 * sin(now * 15)
        at(canvas, pose.x + jolt, y, 0f, pose.scale) {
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
                at(canvas, 20f, 4f, -38 + 46 * abs(sin((age - 0.2f) / 0.25f * PI.toFloat() / 2))) { sketch(canvas, "braco") }
            }
        }
    }

    private fun head(canvas: Canvas, breath: Float) {
        val act = stage.act
        val listening = act == Act.LISTEN && age > 1.3f
        // Dois acenos seguidos, uma pausa, e de novo.
        val beat = (age - 1.3f) % 2.1f
        val nod = if (moving && listening && beat < 0.9f) abs(sin(beat / 0.45f * PI.toFloat())) else 0f
        val asleep = act == Act.SLEEP
        val drop = if (asleep) 5 - 60 * breath else 0f
        at(canvas, if (asleep) 3f else 0f, drop + 7 * nod, pose.tilt, 1f, 1 - 0.05f * nod) {
            sketch(canvas, "cabeca")
            val blink = moving && !asleep && now % 4.3f < 0.13f && !(act == Act.LISTEN && age < 1.2f)
            val lid = if (blink) 1f else pose.lid
            for (side in intArrayOf(-14, 14)) at(canvas, side.toFloat(), -24f) { eye(canvas, lid) }
            val open = if (status.stage == Status.Stage.REPLYING && sinceBoom !in -9f..-0.01f) 6 * min(1f, level * 2.2f) else 0f
            at(canvas, 0f, open) { sketch(canvas, "bico-baixo") }
            sketch(canvas, "bico")
        }
    }

    private fun eye(canvas: Canvas, lid: Float) {
        at(canvas, 0f, 0f, 0f, pose.wide) {
            dot(canvas, 0f, 0f, 11f, 0xFFF0A92E.toInt())
            dot(canvas, pose.lookX, pose.lookY, pose.pupil, 0xFF1B1512.toInt())
            dot(canvas, pose.lookX + 2.5f, pose.lookY - 3, 2.3f, Color.WHITE)
        }
        if (lid < 0.03f) return
        val edge = -13 + 26 * lid
        shape.rewind()
        shape.arcTo(-13.5f, -14.5f, 13.5f, 12.5f, 180f, 180f, true)
        shape.lineTo(12f, edge)
        shape.quadTo(0f, edge + 5, -12f, edge)
        shape.close()
        fill(canvas, shape, 0xFF8A6040.toInt())
        if (lid < 0.8f) return
        shape.rewind()
        shape.moveTo(-10f, 1f)
        shape.quadTo(0f, 8f, 10f, 1f)
        line(canvas, shape, 2.5f, 0xFF3A2517.toInt())
    }

    // Apoio

    private fun sketch(canvas: Canvas, name: String, color: Int = ui.accent) =
        art.getValue(name).draw(canvas, paint, ui.accent, color)

    private inline fun at(
        canvas: Canvas, x: Float, y: Float, turn: Float = 0f, scaleX: Float = 1f, scaleY: Float = scaleX, draw: () -> Unit,
    ) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(turn)
        canvas.scale(scaleX, scaleY)
        draw()
        canvas.restore()
    }

    private inline fun layer(canvas: Canvas, strength: Float, draw: () -> Unit) {
        if (strength <= 0) return
        if (strength < 1) canvas.saveLayerAlpha(-260f, -170f, 260f, 190f, (strength * 255).toInt()) else canvas.save()
        draw()
        canvas.restore()
    }

    private fun dot(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        if (radius <= 0) return
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(x, y, radius, paint)
    }

    private fun circle(canvas: Canvas, radius: Float, width: Float, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.color = color
        canvas.drawCircle(0f, 0f, radius, paint)
    }

    private fun fill(canvas: Canvas, path: Path, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawPath(path, paint)
    }

    private fun line(canvas: Canvas, path: Path, width: Float, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.color = color
        canvas.drawPath(path, paint)
    }

    companion object {
        // Deixa livre o canto do sinal de pronto e o lugar onde a coruja pousa.
        private const val BOARD_WIDTH = 136f
        private const val BOOK_FROM = 0.7f
        private const val BOOK_SECONDS = 2.1f
        private const val PILE = 4
        private const val THROW_SECONDS = 0.45f
        private val INGREDIENTS = listOf("cogumelo", "erva", "estrela")
        private val COVERS = intArrayOf(0xFFA5453C.toInt(), 0xFF3F7A78.toInt(), 0xFFB58A3C.toInt(), 0xFF6D4A86.toInt())
        private val LEAVES = listOf(
            Triple(76f, 28f, 12f), Triple(74f, 34f, -48f), Triple(102f, 62f, 70f),
            Triple(100f, 62f, 125f), Triple(-112f, 66f, -20f), Triple(-104f, 68f, 24f),
        )

        /** Instante mostrado de cada cena quando o celular está com as animações desligadas. */
        private val STILL = mapOf(
            Act.SLEEP to 2f, Act.LISTEN to 2f, Act.TALK to 2f, Act.BOARD to 60f, Act.BOOKS to 5f, Act.CAULDRON to 60f,
        )

        private var watchers = 0

        /** A voz espera a explosão só quando há alguém vendo a coruja. */
        val watched get() = watchers > 0 && ValueAnimator.areAnimatorsEnabled()

        // Conta a partir da criação do app para não perder precisão com o celular ligado há dias.
        private val START = SystemClock.uptimeMillis()

        private fun seconds() = (SystemClock.uptimeMillis() - START) / 1000f + 10

        fun fade(color: Int, alpha: Float) = color and 0xFFFFFF or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

        fun ease(value: Float) = value.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

        private fun part(value: Float) = value - floor(value)

        /** Fração do caminho percorrida em [passed] segundos, igual em qualquer taxa de quadros. */
        private fun near(passed: Float, speed: Float) = 1 - exp(-passed * speed)

        /** Sobe e desce como uma fala, com sílabas e pausas. */
        private fun voice(time: Float) = if (sin(time * 1.7f) < -0.75f) {
            0.04f
        } else {
            max(0.08f, abs(sin(time * 7.3f)) * (0.55f + 0.45f * sin(time * 2.1f + 1)))
        }

        private fun knot(radius: Float, index: Float, ring: Int, level: Float, time: Float): Pair<Float, Float> {
            val angle = index * PI.toFloat() / 6
            val reach = radius + level * 8 * sin(time * 16 + index * 2.6f + ring)
            return reach * sin(angle) to -reach * cos(angle)
        }

        /** Teia do anel, que treme com a voz. */
        private fun weave(web: Path, level: Float, time: Float) {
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
