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
import app.assistente.SceneStage.Act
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
 * Personagem que cochila, ouve, folheia livros, escreve no quadro e prepara a resposta.
 * Aqui fica o que é igual em todos; cada tema desenha o seu personagem e a sua sala.
 * As medidas são as do desenho original, com o centro do anel no zero e 390 unidades de largura.
 */
@SuppressLint("ViewConstructor")
abstract class SceneView(protected val ui: Ui, start: Pose, light: Float) : StageView(ui.context) {
    class Pose(
        var x: Float, var y: Float, var scale: Float, var lid: Float = 0f, var wide: Float = 1f,
        var lookX: Float = 0f, var lookY: Float = 0f, var tilt: Float = 0f, var pupil: Float = 6f, var turn: Float = 0f,
    )

    /** Uma linha do quadro: lugar, tamanho da letra e cor. */
    protected class Line(val baseline: Float, val size: Float, val color: Int)
    protected class Row(val text: String, val line: Line, val size: Float, val width: Float)

    protected val art = Sketch.load(context, ui.skin.drawings!!)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val chalk = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = ui.titleFont()
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, 190f, intArrayOf(fade(ui.accent, light), fade(ui.accent, light / 2), fade(ui.accent, 0f)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
    }
    protected val shape = Path()

    protected val stage = SceneStage()
    protected var status = Status()
        private set
    protected var pose = start
        private set
    protected var now = seconds()
        private set
    protected var level = 0.1f
        private set
    protected var flying = false
        private set
    private var watching = false
    protected var boardShown = 0f
        private set
    protected var deskShown = 0f
        private set
    protected var answerShown = 0f
        private set
    private var rows = emptyList<Row>()

    protected abstract val lines: List<Line>
    protected abstract val covers: IntArray
    protected abstract val ingredients: List<String>
    protected abstract val tickColor: Int

    /** Cores da fumaça que leva a resposta até o papel. */
    abstract val smokeColors: IntArray

    /** Transparência da cena com a escuta desligada. */
    protected open val resting = 0.55f

    /** Onde o personagem quer estar, e com que cara. */
    protected abstract fun goal(): Pose

    /** Desenha a sala e o personagem, já nas unidades do desenho. */
    protected abstract fun scene(canvas: Canvas)

    /** Fumaça desenhada por cima da tela toda; precisa ser redesenhada junto com a cena. */
    var smoke: SmokeView? = null

    protected val moving get() = ValueAnimator.areAnimatorsEnabled()
    protected val age get() = if (moving) now - stage.since else STILL.getValue(stage.act)
    protected val sinceBoom get() = if (stage.act == Act.CAULDRON) age - stage.boom else -1f
    protected val talking get() = status.stage == Status.Stage.REPLYING

    /** Tamanho de uma unidade do desenho e altura do centro do anel nesta tela. */
    val unit get() = min(width / 390f, height / 312f)
    val middle get() = height / 2f - 9 * unit

    override val busy get() = moving && stage.busy(seconds())
    override val reveal get() = if (stage.act == Act.CAULDRON) ease((sinceBoom - 0.3f) / 0.9f) else 1f

    /** Segundos desde a explosão, ou nulo sem fumaça. */
    val smokeAge get() = sinceBoom.takeIf { moving && it > 0 && it < SceneStage.SMOKE_SECONDS }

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
        alpha = if (status.running) 1f else resting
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
            flying || stage.act == Act.BOARD || stage.act == Act.CAULDRON && sinceBoom < SceneStage.SMOKE_SECONDS -> 16L
            stage.act == Act.SLEEP && !stage.busy(now) -> 66L
            else -> 33L
        }
        postDelayed(frame, delay)
    }

    // Movimento

    /** Aproxima o personagem da pose da cena atual. */
    private fun advance() {
        val time = seconds()
        val passed = (time - now).coerceIn(0f, 0.1f)
        val had = reveal
        now = time
        val target = when {
            stage.act == Act.LISTEN -> Status.voice
            talking -> voice(now * 0.8f) * 0.5f
            else -> 0.12f + 0.1f * sin(now * 1.6f)
        }
        level += (target - level) * near(passed, if (target > level) 24f else 7.5f)

        val goal = goal()
        val far = hypot(goal.x - pose.x, goal.y - pose.y)
        val writing = stage.act == Act.BOARD && age in SceneStage.WRITE_FROM..SceneStage.PERCH_AT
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
            pose.turn += (goal.turn - pose.turn) * turn
        }
        flying = moving && (far > 12 || stage.act == Act.BOARD && age < SceneStage.PERCH_AT)
        val step = passed / 0.3f
        boardShown = approach(boardShown, stage.act == Act.BOARD, step)
        deskShown = approach(deskShown, stage.act == Act.BOOKS || stage.act == Act.CAULDRON, step)
        answerShown = approach(answerShown, stage.act == Act.CAULDRON, step)
        if (reveal != had) onReveal()
        smoke?.invalidate()
    }

    private fun approach(value: Float, on: Boolean, step: Float) = when {
        !moving -> if (on) 1f else 0f
        on -> min(1f, value + step)
        else -> max(0f, value - step)
    }

    /** Ponta da varinha ou da caneta, onde a escrita está. */
    protected fun tip(): Pair<Float, Float> {
        val tick = tick()
        if (rows.isEmpty() || age > SceneStage.TICK_AT - 0.2f) {
            return if (tick < 0.35f) 56 + 34 * tick to -66 + 40 * tick else 68 + 34 * (tick - 0.35f) to -52 - 46 * (tick - 0.35f)
        }
        val i = floor((age - SceneStage.WRITE_FROM) / SceneStage.WRITE_LINE).toInt().coerceIn(0, rows.lastIndex)
        val done = written(i)
        val wiggle = if (writing()) 6 * sin(age * 23) else 0f
        return -84 + rows[i].width * done to rows[i].line.baseline - 7 + wiggle
    }

    protected fun written(row: Int) =
        ((age - SceneStage.WRITE_FROM - row * SceneStage.WRITE_LINE) / (SceneStage.WRITE_LINE - 0.15f)).coerceIn(0f, 1f)

    protected fun tick() = ((age - SceneStage.TICK_AT) / 0.4f).coerceIn(0f, 1f)

    protected fun writing() = stage.act == Act.BOARD &&
        (rows.indices.any { written(it) > 0 && written(it) < 1 } || tick() > 0 && tick() < 1)

    /** Ajusta cada linha do quadro para caber na largura. */
    private fun write(texts: List<String>): List<Row> = texts.zip(lines).map { (text, line) ->
        chalk.textSize = line.size
        while (chalk.measureText(text) > BOARD_WIDTH && chalk.textSize > line.size * 0.55f) chalk.textSize -= 0.5f
        val fits = TextUtils.ellipsize(text, chalk, BOARD_WIDTH, TextUtils.TruncateAt.END).toString()
        Row(fits, line, chalk.textSize, chalk.measureText(fits))
    }

    // Desenho

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(width / 2f, middle)
        canvas.scale(unit, unit)
        scene(canvas)
        canvas.restore()
    }

    protected fun halo(canvas: Canvas) {
        canvas.save()
        canvas.scale(0.9f + level * 0.18f, 0.9f + level * 0.18f)
        canvas.drawCircle(0f, 0f, 190f, glow)
        canvas.restore()
    }

    protected fun board(canvas: Canvas) {
        sketch(canvas, "quadro")
        rows.forEachIndexed { i, row ->
            canvas.save()
            canvas.clipRect(-90f, row.line.baseline - row.size, -84 + (row.width + 2) * written(i), row.line.baseline + row.size * 0.45f)
            chalk.textSize = row.size
            chalk.color = row.line.color
            canvas.drawText(row.text, -84f, row.line.baseline, chalk)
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
        line(canvas, shape, 7f, tickColor)
    }

    /** Livros fechados: os que chegam da estante, os que voam e a pilha na escrivaninha. */
    protected fun books(canvas: Canvas) {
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
                        sketch(canvas, "livro", covers[i % covers.size])
                    }
                }
                coming > 0 && coming < 0.67f -> {
                    val p = ease(coming / 0.67f)
                    at(canvas, 150 - 216 * p, -72 + 112 * p - 50 * p * (1 - p), -360 * (1 - p)) {
                        sketch(canvas, "livro", covers[i % covers.size])
                    }
                }
            }
        }
    }

    protected fun openBook(canvas: Canvas) {
        if (age < BOOK_FROM) return
        val turn = floor((age - BOOK_FROM) / BOOK_SECONDS)
        val time = age - BOOK_FROM - turn * BOOK_SECONDS
        val open = ease((time - 0.3f) / 0.25f) * (1 - ease((time - 1.95f) / 0.15f))
        if (open < 0.05f) return
        at(canvas, -66f, 42 + 2 * sin(now * 3), 0f, 0.74f * open, 0.74f) {
            sketch(canvas, "livro-aberto", covers[turn.toInt() % covers.size])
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

    protected fun throwing(canvas: Canvas) = stage.throws.forEachIndexed { i, start ->
        val p = (age - start) / THROW_SECONDS
        if (p > 0 && p < 1) {
            at(canvas, -26 + 106 * p, 4 + 28 * p - 138 * p * (1 - p), 300 * p, 0.95f) { sketch(canvas, ingredients[i], covers[i]) }
        }
    }

    /** Clarão e fumaça, no instante em que a resposta fica pronta. */
    protected fun explosion(canvas: Canvas, color: Int) {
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
            fill(canvas, shape, fade(color, 1 - flash * flash))
        }
        repeat(12) { i ->
            val p = (time - i * 0.03f) / 1.9f
            if (p > 0 && p < 1) {
                val angle = -PI.toFloat() / 2 + (i - 5.5f) * 0.27f
                val reach = 92 * sqrt(p)
                dot(
                    canvas, 80 + reach * cos(angle) * 0.95f, 16 + reach * sin(angle) - 12 * p,
                    9 + 25 * sqrt(p) + i % 3 * 4, fade(smokeColors[i % 3], 0.85f * (1 - p)),
                )
            }
        }
    }

    protected fun snore(canvas: Canvas, x: Float, y: Float, color: Int) {
        if (!status.running) return
        repeat(3) { i ->
            val life = part(now * 0.32f + i / 3f)
            chalk.textSize = 26 * (0.55f + life * 0.6f)
            chalk.color = color
            chalk.alpha = (255 * sin(life * PI.toFloat()) * pose.lid.coerceIn(0f, 1f)).toInt()
            canvas.drawText("z", x + life * 34 + 5 * sin(life * 7), y - life * 56, chalk)
        }
        chalk.alpha = 255
    }

    protected fun hop() = if (moving && age < 0.6f) -16 * sin(age / 0.6f * PI.toFloat()) else 0f

    /** Deslocamento do corpo: pulo ao acordar, balanço no voo e susto na explosão. */
    protected fun shiftX() = if (sinceBoom > 0 && sinceBoom < 0.5f) -7 * sin(sinceBoom / 0.5f * PI.toFloat()) else 0f

    protected fun shiftY(sway: Float): Float {
        var y = if (stage.act == Act.LISTEN) hop() else 0f
        if (flying) {
            y += 3 * sin(now * sway)
            if (stage.act != Act.BOARD) y -= min(34f, hypot(goal().x - pose.x, goal().y - pose.y) * 0.3f)
        }
        return y
    }

    protected fun breath() = if (stage.act == Act.SLEEP) 0.03f * sin(now * 1.7f) else 0.012f * sin(now * 2.6f)

    protected fun tossing() = stage.act == Act.CAULDRON && !flying && age > 0.2f && age < stage.throws.last() + 0.4f

    protected fun toss() = -38 + 46 * abs(sin((age - 0.2f) / 0.25f * PI.toFloat() / 2))

    /** Dois acenos seguidos, uma pausa, e de novo. */
    protected fun nod(): Float {
        val beat = (age - 1.3f) % 2.1f
        return if (moving && stage.act == Act.LISTEN && age > 1.3f && beat < 0.9f) abs(sin(beat / 0.45f * PI.toFloat())) else 0f
    }

    protected fun lid(): Float {
        val act = stage.act
        val blink = moving && act != Act.SLEEP && now % 4.3f < 0.13f && !(act == Act.LISTEN && age < 1.2f)
        return if (blink) 1f else pose.lid
    }

    /** Abertura da boca, de 0 a 1. Antes da explosão ele ainda não começou a falar. */
    protected fun mouth() = if (talking && sinceBoom !in -9f..-0.01f) min(1f, level * 2.2f) else 0f

    protected fun eye(canvas: Canvas, lid: Float, iris: Int, pupil: Int, skin: Int, lash: Int) {
        at(canvas, 0f, 0f, 0f, pose.wide) {
            dot(canvas, 0f, 0f, 11f, iris)
            dot(canvas, pose.lookX, pose.lookY, pose.pupil, pupil)
            dot(canvas, pose.lookX + 2.5f, pose.lookY - 3, 2.3f, Color.WHITE)
        }
        if (lid < 0.03f) return
        val edge = -13 + 26 * lid
        shape.rewind()
        shape.arcTo(-13.5f, -14.5f, 13.5f, 12.5f, 180f, 180f, true)
        shape.lineTo(12f, edge)
        shape.quadTo(0f, edge + 5, -12f, edge)
        shape.close()
        fill(canvas, shape, skin)
        if (lid < 0.8f) return
        shape.rewind()
        shape.moveTo(-10f, 1f)
        shape.quadTo(0f, 8f, 10f, 1f)
        line(canvas, shape, 2.5f, lash)
    }

    // Apoio

    protected fun sketch(canvas: Canvas, name: String, color: Int = ui.accent) =
        art.getValue(name).draw(canvas, paint, ui.accent, color)

    protected inline fun at(
        canvas: Canvas, x: Float, y: Float, turn: Float = 0f, scaleX: Float = 1f, scaleY: Float = scaleX, draw: () -> Unit,
    ) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(turn)
        canvas.scale(scaleX, scaleY)
        draw()
        canvas.restore()
    }

    protected inline fun layer(canvas: Canvas, strength: Float, draw: () -> Unit) {
        if (strength <= 0) return
        if (strength < 1) canvas.saveLayerAlpha(-260f, -170f, 260f, 190f, (strength * 255).toInt()) else canvas.save()
        draw()
        canvas.restore()
    }

    protected fun dot(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        if (radius <= 0) return
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(x, y, radius, paint)
    }

    protected fun circle(canvas: Canvas, radius: Float, width: Float, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.color = color
        canvas.drawCircle(0f, 0f, radius, paint)
    }

    protected fun fill(canvas: Canvas, path: Path, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawPath(path, paint)
    }

    protected fun line(canvas: Canvas, path: Path, width: Float, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.color = color
        canvas.drawPath(path, paint)
    }

    companion object {
        // Deixa livre o canto do sinal de pronto e o lugar onde o personagem pousa.
        private const val BOARD_WIDTH = 136f
        private const val BOOK_FROM = 0.7f
        private const val BOOK_SECONDS = 2.1f
        private const val PILE = 4
        const val THROW_SECONDS = 0.45f

        /** Instante mostrado de cada cena quando o celular está com as animações desligadas. */
        private val STILL = mapOf(
            Act.SLEEP to 2f, Act.LISTEN to 2f, Act.TALK to 2f, Act.BOARD to 60f, Act.BOOKS to 5f, Act.CAULDRON to 60f,
        )

        private var watchers = 0

        /** A voz espera a explosão só quando há alguém vendo a cena. */
        val watched get() = watchers > 0 && ValueAnimator.areAnimatorsEnabled()

        // Conta a partir da criação do app para não perder precisão com o celular ligado há dias.
        private val START = SystemClock.uptimeMillis()

        private fun seconds() = (SystemClock.uptimeMillis() - START) / 1000f + 10

        fun fade(color: Int, alpha: Float) = color and 0xFFFFFF or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

        fun ease(value: Float) = value.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

        fun part(value: Float) = value - floor(value)

        /** Fração do caminho percorrida em [passed] segundos, igual em qualquer taxa de quadros. */
        private fun near(passed: Float, speed: Float) = 1 - exp(-passed * speed)

        /** Sobe e desce como uma fala, com sílabas e pausas. */
        private fun voice(time: Float) = if (sin(time * 1.7f) < -0.75f) {
            0.04f
        } else {
            max(0.08f, abs(sin(time * 7.3f)) * (0.55f + 0.45f * sin(time * 2.1f + 1)))
        }
    }
}
