package app.assistente

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

/** Busca artigos da Wikipédia em português. Recebe só o tema, nunca a pergunta inteira. */
object Wikipedia {
    data class Article(val title: String, val url: String, val text: String)

    private const val API = "https://pt.wikipedia.org/w/api.php?format=json&formatversion=2&action=query&redirects=1"
    private const val ARTICLES = 3
    private const val LONG = 7000
    private const val SHORT = 1500

    /** O artigo principal vem com mais texto; os outros, só com a introdução. Sem rede, volta vazio. */
    fun search(topic: String): List<Article> = runCatching {
        val term = URLEncoder.encode(topic, "UTF-8")
        val found = parse(
            get(
                "$API&generator=search&gsrsearch=$term&gsrlimit=$ARTICLES&prop=extracts%7Cinfo&inprop=url" +
                    "&exintro=1&explaintext=1&exlimit=$ARTICLES",
            ),
        )
        val first = found.firstOrNull() ?: return@runCatching found
        val title = URLEncoder.encode(first.title, "UTF-8")
        val full = runCatching { parse(get("$API&titles=$title&prop=extracts%7Cinfo&inprop=url&explaintext=1")) }
            .getOrNull()?.firstOrNull()?.text.orEmpty()
        found.mapIndexed { i, article ->
            article.copy(text = if (i == 0) full.ifEmpty { article.text }.take(LONG) else article.text.take(SHORT))
        }
    }.getOrDefault(emptyList())

    /** Artigos com texto, na ordem de relevância da busca. */
    fun parse(body: String): List<Article> {
        val pages = JSONObject(body).optJSONObject("query")?.optJSONArray("pages") ?: return emptyList()
        return (0 until pages.length()).mapNotNull(pages::optJSONObject)
            .sortedBy { it.optInt("index") }
            .map { Article(it.optString("title"), it.optString("fullurl"), it.optString("extract").trim()) }
            .filter { it.text.isNotEmpty() && it.url.startsWith("https://") }
    }

    private fun get(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("User-Agent", "AssistenteAndroid/1.0 (app de uso pessoal)")
            return connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }
}
