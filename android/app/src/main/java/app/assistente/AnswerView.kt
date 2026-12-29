package app.assistente

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.text.TextUtils
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ScrollView

/** Resposta longa em um painel que rola: a lista da agenda ou uma pesquisa inteira, com as fontes e as sugestões do Google. */
@SuppressLint("ViewConstructor")
class AnswerView(private val ui: Ui, private val open: (Uri) -> Unit) : ScrollView(ui.context) {
    private var shown: Research.Answer? = null
    private var web: WebView? = null

    init {
        background = ui.notepad()
        clipToOutline = true
        // O texto rola por baixo da espiral, não por cima dela.
        if (ui.skin == Skin.CLINIC) setPadding(0, ui.dp(26), 0, 0)
        isVerticalScrollBarEnabled = false
        visibility = View.GONE
    }

    /** Mostra o conteúdo aos poucos; o papel fica sempre visível. */
    fun reveal(amount: Float) {
        getChildAt(0)?.alpha = amount
    }

    fun show(answer: Research.Answer?) {
        if (answer === shown) return
        // Uma pesquisa cresce enquanto chega: não volta ao começo se a pessoa já rolou.
        val grew = answer != null && shown?.let { it.text.isNotEmpty() && answer.text.startsWith(it.text) } == true
        shown = answer
        web?.destroy()
        web = null
        removeAllViews()
        visibility = if (answer == null) View.GONE else View.VISIBLE
        if (answer == null) return
        if (!grew) scrollTo(0, 0)
        addView(
            ui.column(12).apply {
                setPadding(ui.dp(20), ui.dp(if (ui.skin == Skin.CLINIC) 4 else 18), ui.dp(20), ui.dp(18))
                addView(ui.text(answer.text, if (ui.skin.scenic) 19f else 17f, color = ui.skin.ink))
                answer.suggestions?.let { addView(suggestions(it), ui.wide()) }
                if (!answer.fromAi) return@apply
                if (answer.sources.isEmpty()) {
                    addView(ui.text("Sem fontes: a IA respondeu com o que já sabe, sem pesquisar na internet.", 14f, color = ui.skin.inkSoft))
                } else {
                    addView(ui.heading("Fontes", 16f, ui.skin.ink))
                    answer.sources.forEach { source ->
                        addView(
                            ui.text(source.title, 15f, 700, ui.inkAccent).apply {
                                minHeight = ui.dp(44)
                                gravity = android.view.Gravity.CENTER_VERTICAL
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                setOnClickListener { open(Uri.parse(source.url)) }
                            },
                        )
                    }
                }
            },
        )
    }

    /** O HTML vem do Google e aparece como veio. Sem JavaScript, e os toques abrem no navegador. */
    private fun suggestions(html: String) = WebView(context).apply {
        web = this
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled = false
        settings.allowContentAccess = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.scheme == "https") open(request.url)
                return true
            }
        }
        loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }
}
