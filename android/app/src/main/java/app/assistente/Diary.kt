package app.assistente

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * O diário do Modo de teste: o que o app ouviu, entendeu, fez e quanto demorou. Fica só no aparelho, e a pessoa copia se quiser.
 * Do que toca em notas, agenda e alarmes, guarda só as palavras de comando. No Consultório, nenhuma frase.
 */
object Diary {
    class Line(val at: Long, val text: String)

    /** Um pedido, do chamado ao fim, ou um aviso solto. */
    class Entry(val id: Long, val lines: List<Line>)

    private const val TAG = "Assistente"
    private const val LIMIT = 400_000L
    private const val LONG = 160
    private const val BREAK = '\u0001'
    private val io = Executors.newSingleThreadExecutor { Thread(it, "diario").apply { isDaemon = true } }
    private var app: Context? = null
    private var caught = false

    @Volatile var on = false
        private set
    private var turn = 0L
    private var last = 0L
    private var hide = false
    private var personal = false
    private val said = mutableMapOf<String, Long>()

    private fun file() = app?.let { File(it.filesDir, "diario.tsv") }

    fun start(context: Context) {
        app = context.applicationContext
        turn = 0
        on = Prefs(context).testMode
        if (!caught) {
            caught = true
            val before = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching {
                    problem("O app fechou por um erro (${thread.name})", error)
                    io.submit {}.get(2, TimeUnit.SECONDS)
                }
                before?.uncaughtException(thread, error)
            }
        }
        if (on) io.execute { runCatching(::exits) }
    }

    fun turn(value: Boolean) {
        val context = app ?: return
        val prefs = Prefs(context)
        prefs.testMode = value
        // O que aconteceu antes de ligar não entra.
        if (value) prefs.exitsSeen = System.currentTimeMillis()
        turn = 0
        on = value
    }

    /** Por que o Android ou o próprio app encerrou o processo desde a última vez. */
    private fun exits() {
        val context = app ?: return
        val prefs = Prefs(context)
        val seen = prefs.exitsSeen
        val all = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 10).filter { it.timestamp > seen }
        prefs.exitsSeen = all.maxOfOrNull { it.timestamp } ?: return
        all.sortedBy { it.timestamp }.forEach { write(it.timestamp, it.timestamp, "O app foi encerrado: ${reason(it.reason)}") }
    }

    private fun reason(code: Int) = when (code) {
        ApplicationExitInfo.REASON_CRASH -> "erro no app"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "erro em uma biblioteca do app"
        ApplicationExitInfo.REASON_ANR -> "ficou sem responder"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "faltou memória no celular"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "o Android achou que ele gastava demais"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "fechado pela pessoa ou por uma atualização"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "uma permissão mudou"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "uma versão nova foi instalada"
        else -> "motivo $code do Android"
    }

    @Synchronized
    fun begin(how: String, clinic: Boolean, personal: Boolean = false) {
        if (!on) return
        turn = fresh()
        hide = clinic
        this.personal = personal
        said.clear()
        put(turn, how)
    }

    @Synchronized
    fun end(how: String = "Fim") {
        if (turn != 0L) add(how)
        turn = 0
    }

    /** Um passo sem nada do que a pessoa disse. */
    @Synchronized
    fun add(text: String) {
        if (!on) return
        put(if (turn != 0L) turn else fresh(), text)
    }

    /** Um passo que pode citar o que a pessoa pediu, como o nome da música. */
    @Synchronized
    fun detail(text: String) {
        if (!on) return
        if (turn == 0L) hide = app?.let { Prefs(it).skin == Skin.CLINIC } ?: true
        add(if (hide || turn != 0L && personal) "(detalhes escondidos)" else text)
    }

    /** O pedido atual mexe com notas, agenda ou alarmes. */
    @Synchronized
    fun about(personal: Boolean) {
        this.personal = personal
    }

    /** [private] diz se a frase é pessoal; daí em diante o pedido inteiro é. Em um ditado, nem as palavras de comando ficam. */
    @Synchronized
    fun heard(text: String?, how: String, private: Boolean, dictation: Boolean) {
        if (!on) return
        personal = personal || private
        val shown = when {
            text == null -> "nada"
            dictation -> "(ditado, ${words(text)})"
            else -> shown(text)
        }
        add("Ouviu: $shown\n$how")
    }

    @Synchronized
    fun replied(text: String, id: String) {
        if (!on) return
        said[id] = System.currentTimeMillis()
        add("Respondeu: ${shown(text)}")
    }

    /** A voz começou a sair. */
    @Synchronized
    fun sounded(id: String) {
        val at = said.remove(id) ?: return
        if (on && turn != 0L) add("Voz começou ${System.currentTimeMillis() - at} ms depois")
    }

    /** Anota também no registro do Android. */
    @Synchronized
    fun problem(what: String, error: Throwable) {
        Log.w(TAG, what, error)
        if (!on) return
        val quiet = turn != 0L && personal || (app?.let { Prefs(it).skin == Skin.CLINIC } ?: true)
        add("ERRO: $what\n${trace(error, quiet)}")
    }

    internal fun trace(error: Throwable, quiet: Boolean): String {
        val chain = generateSequence(error) { it.cause }.take(3).joinToString("\ncausa: ") {
            it.javaClass.simpleName + if (quiet) "" else ": " + it.message.orEmpty().replace(SECRET, "(chave)").take(LONG)
        }
        val at = error.stackTrace.filter { it.className.startsWith("app.assistente") }.take(4)
        return chain + at.joinToString("") { "\nem ${it.fileName}:${it.lineNumber}" }
    }

    private fun shown(text: String) = when {
        hide -> "(escondido, ${words(text)})"
        personal -> mask(text)
        text.length > LONG -> text.take(LONG) + "… (${text.length} letras)"
        else -> text
    }

    private fun words(text: String) = text.split(Regex("\\s+")).count { it.isNotEmpty() }.let { if (it == 1) "1 palavra" else "$it palavras" }

    /** Só ficam palavras de comando e datas; o resto vira "•". Números somem, porque uma nota pode ter senha ou telefone. */
    internal fun mask(text: String): String = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.take(40).joinToString(" ") { word ->
        val plain = AppointmentParser.fold(word).trim { !it.isLetterOrDigit() }
        if (plain in KNOWN) plain else "•"
    }

    internal fun isPersonal(command: Command, text: String): Boolean {
        val body = AppointmentParser.fold(text)
        return when (command) {
            is Command.Note, is Command.Schedule, is Command.Reschedule, is Command.ReadDay, Command.NextAppointment, is Command.Clock -> true
            else -> PERSONAL.containsMatchIn(body) || Ask.isPrivate(body)
        }
    }

    /** O tipo do pedido, sem o conteúdo. */
    fun describe(command: Command): String = when (command) {
        is Command.Note -> "Nota, " + when (val order = command.order) {
            is NoteOrder.Write -> "escrever" + has("título", order.note) + has("texto", order.text) + (if (order.new) ", nova" else "") + if (order.list) ", lista" else ""
            is NoteOrder.Read -> "ler" + has("título", order.note) + if (order.open) ", abrir" else ""
            is NoteOrder.ReadAt -> "marcar leitura" + has("título", order.note) + has("hora", order.at.time)
            is NoteOrder.StopReading -> "parar leitura" + has("título", order.note) + has("hora", order.time)
            is NoteOrder.Open -> "abrir" + has("título", order.note)
            is NoteOrder.Erase -> "apagar" + has("título", order.note) + has("texto", order.text) + has("linha", order.line) + (if (order.clear) ", todo o texto" else "") + if (order.all) ", todas" else ""
            NoteOrder.Titles -> "títulos"
            NoteOrder.WhenRead -> "leituras marcadas"
            is NoteOrder.Edit -> "pôr e tirar itens"
            NoteOrder.Unclear -> "sem dizer o que fazer"
        }
        is Command.Schedule -> "Marcar compromisso" + command.draft.run { has("título", title) + has("dia", date) + has("hora", time) + has("repetição", repeat) }
        is Command.Reschedule -> (if (command.change.move) "Remarcar" else "Desmarcar") +
            command.change.run { has("título", title) + has("dia", date) + has("hora", time) + has("novo horário", to) + (if (all) ", vários" else "") + if (forever) ", repetição inteira" else "" }
        is Command.Clock -> "Relógio, ${command.order.javaClass.simpleName}"
        is Command.Volume -> "Volume"
        else -> command.javaClass.simpleName
    }

    private fun has(what: String, value: Any?) = if (value == null) "" else ", com $what"

    private fun fresh() = maxOf(System.currentTimeMillis(), last + 1).also { last = it }

    private fun put(id: Long, text: String) {
        val now = System.currentTimeMillis()
        io.execute { runCatching { write(id, now, text) } }
    }

    private fun write(id: Long, at: Long, text: String) {
        val file = file() ?: return
        if (file.length() > LIMIT) {
            // Fica a metade mais nova, sem cortar um pedido ao meio.
            val lines = file.readLines()
            val half = lines.drop(lines.size / 2)
            val cut = half.first().substringBefore('\t')
            file.writeText(half.dropWhile { it.substringBefore('\t') == cut }.joinToString("") { it + "\n" })
        }
        file.appendText("$id\t$at\t${text.replace('\n', BREAK).replace('\t', ' ')}\n")
    }

    /** Dos mais novos aos mais antigos. */
    fun all(): List<Entry> = io.submit<List<Entry>> {
        val file = file()?.takeIf { it.exists() } ?: return@submit emptyList()
        file.readLines().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            val id = parts[0].toLongOrNull()
            val at = parts.getOrNull(1)?.toLongOrNull()
            if (parts.size == 3 && id != null && at != null) id to Line(at, parts[2].replace(BREAK, '\n')) else null
        }.groupBy({ it.first }, { it.second }).map { Entry(it.key, it.value) }.sortedByDescending { it.id }
    }.get()

    fun remove(id: Long) = io.submit {
        val file = file()?.takeIf { it.exists() } ?: return@submit
        file.writeText(file.readLines().filter { it.substringBefore('\t') != id.toString() }.joinToString("") { it + "\n" })
    }.get().let {}

    fun clear() = io.submit { file()?.delete() }.get().let {}

    /** Formatos das chaves do Google e do Hugging Face. */
    private val SECRET = Regex("AIza[\\w-]+|AQ\\.[\\w.-]+|hf_\\w+")
    private val PERSONAL = Regex(
        "\\b(?:notas?|listas?|anot\\w+|agenda|agende|compromissos?|lembr\\w+|alarmes?|despertador|timer|marque|marca|remarque|remarca|desmarque|desmarca|cancel\\w+|apag\\w+|mensage\\w+|recado)\\b",
    )
    private val KNOWN = (
        "o a os as um uma uns umas de do da dos das e em no na nos nas para pra pro por com sem que me mim meu minha meus minhas eu voce ele ela ao aos se ou " +
            "nota notas lista listas bloco item itens linha titulo titulos texto nome chamada chamado agenda compromisso compromissos evento lembrete alarme alarmes despertador timer relogio " +
            "crie cria criar abra abre abrir leia le ler anote anota anotar escreva escreve adicione adiciona adicionar coloque coloca colocar ponha acrescente acrescenta inclua " +
            "apague apaga apagar remova remove remover tire tira tirar exclua exclui excluir delete deleta limpe limpa marque marca marcar agende agenda agendar remarque remarca remarcar " +
            "desmarque desmarca desmarcar cancele cancela cancelar mude muda mudar passe passa passar adie acorde acorda acordar lembre lembra lembrar avise desligue desliga desligar pare para parar " +
            "mostre mostra diga diz fale fala recite recita recitar quero queria pode poderia preciso favor nova novo ultima ultimo primeira primeiro proximo proxima toda todo todas todos essa esse esta este isso " +
            "hoje amanha depois segunda terca quarta quinta sexta sabado domingo feira semana mes dia dias hora horas minuto minutos manha tarde noite meia meio " +
            "sim nao pronto pode certo confirma confirmar deixa la tudo bem qual quais quando quantos quantas tenho tem o que " +
            "anotei apaguei marquei remarquei desmarquei guardei criei encontrei entendi ouvi desbloqueie celular dizer ditar acabar repetir mais nada nenhuma nenhum vazio consegui marcado marcada abrindo"
        ).split(' ').toSet()
}
