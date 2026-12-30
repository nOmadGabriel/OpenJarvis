package app.assistente

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** O que testar nesta versão. Troque a lista a cada versão. */
object Script {
    class Test(val id: String, val title: String, val how: String)
    class Result(val ok: Boolean, val at: Long, val comment: String)

    val tests = listOf(
        Test("hora", "Pedido simples", "Chame pelo nome e pergunte: que horas são? Ele deve responder logo."),
        Test("pesquisa", "Pesquisa do seu jeito", "Peça uma explicação sobre qualquer assunto, sem dizer “pesquise”. A voz deve começar antes de o texto terminar."),
        Test("ruido", "Chamar com música tocando", "Deixe uma música tocando no celular e chame pelo nome."),
        Test("musica", "Música com a tela bloqueada", "Bloqueie a tela e peça uma música. Ele deve pedir o desbloqueio e tocar a música certa."),
        Test("lista", "Criar uma lista", "Diga: crie uma lista de teste. Dite três itens e diga pronto. Cada item deve ficar em uma linha."),
        Test("apagar", "Apagar um item por voz", "Peça para apagar um dos itens da lista de teste e confirme."),
        Test("leitura", "Leitura marcada no silencioso", "Marque a leitura da lista de teste para daqui a alguns minutos, ponha no silencioso e bloqueie a tela."),
        Test("alarme", "Alarme com a tela bloqueada", "Bloqueie a tela e peça um alarme para daqui a alguns minutos. Quando tocar, peça para parar."),
    )

    private fun store(context: Context) = context.getSharedPreferences("roteiro", Context.MODE_PRIVATE)
    private fun key(context: Context, id: String) = "${Report.version(context)}/$id"

    fun result(context: Context, id: String): Result? {
        val parts = store(context).getString(key(context, id), null)?.split('|', limit = 3) ?: return null
        return Result(parts[0] == "1", parts[1].toLong(), parts[2])
    }

    fun save(context: Context, id: String, ok: Boolean, comment: String) =
        store(context).edit().putString(key(context, id), "${if (ok) 1 else 0}|${System.currentTimeMillis()}|${comment.trim()}").apply()

    fun clear(context: Context) = store(context).edit().clear().apply()
}

/** O texto que a pessoa vê e copia. */
object Report {
    /** Cabe em uma mensagem; os pedidos mais novos têm a vez. */
    private const val LIMIT = 40_000

    fun version(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    fun phone(context: Context, measures: String): String {
        val prefs = Prefs(context)
        fun yes(value: Boolean) = if (value) "sim" else "não"
        fun allowed(permission: String) = yes(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)
        val on = listOfNotNull(
            "resposta".takeIf { prefs.answerLocked }, "relógio".takeIf { prefs.clockLocked }, "marcar".takeIf { prefs.scheduleLocked },
            "anotar".takeIf { prefs.writeNotesLocked }, "ler notas".takeIf { prefs.readNotesLocked }, "ler agenda".takeIf { prefs.readAgendaLocked },
        )
        return listOf(
            "Versão ${version(context)}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})",
            "Visual ${prefs.skin.name}, voz ${prefs.voice?.label ?: "do celular"}, velocidade ${prefs.speed}, exigência ${prefs.threshold}%, nome ensinado: ${yes(prefs.nameTaught)}",
            "Microfone: ${allowed(Manifest.permission.RECORD_AUDIO)}, agenda: ${allowed(Manifest.permission.READ_CALENDAR)}, música: ${yes(MusicController(context).hasAccess())}, " +
                "assistente do celular: ${yes(ClockControl.canOpenApps(context))}, " +
                "sem limite de bateria: ${yes(context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName))}",
            "Pesquisa: ${if (KeyVault(context).has()) prefs.researchWay?.let { "${it.model}${if (it.search) " com busca" else ""}" } ?: "ligada, ainda sem uso" else "sem chave"}",
            "Spotify: ${MusicController(context).spotifyVersion() ?: "não encontrado"}",
            "Com a tela bloqueada: ${on.joinToString(", ").ifEmpty { "nada" }}",
        ).joinToString("\n") + "\n" + measures
    }

    fun script(context: Context): String = Script.tests.joinToString("\n") { test ->
        val result = Script.result(context, test.id)
        val mark = if (result == null) "Não testado" else (if (result.ok) "Funcionou" else "NÃO FUNCIONOU") + " (${moment(result.at)})"
        "${test.title}: $mark" + result?.comment?.takeIf { it.isNotEmpty() }?.let { "\n  Comentário: $it" }.orEmpty()
    }

    fun entry(entry: Diary.Entry): String {
        val start = entry.lines.first().at
        return entry.lines.joinToString("\n") { line ->
            val after = if (line.at == start) "" else String.format(Locale.forLanguageTag("pt-BR"), "+%.1f s ", (line.at - start) / 1000.0)
            after + line.text.replace("\n", "\n    ")
        }
    }

    fun moment(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d/M H:mm:ss"))

    /** Os pedidos que cabem, dos mais novos aos mais antigos. */
    fun fitting(entries: List<Diary.Entry>): List<Diary.Entry> {
        var size = 0
        return entries.takeWhile { size += entry(it).length + 20; size <= LIMIT }
    }

    fun whole(phone: String, script: String, entries: List<Diary.Entry>) =
        "RELATÓRIO DO MODO DE TESTE\n\nCELULAR\n$phone\n\nROTEIRO\n$script\n\nDIÁRIO (mais novos primeiro)\n" +
            entries.joinToString("\n\n") { "[${moment(it.id)}]\n${entry(it)}" }.ifEmpty { "vazio" }
}
