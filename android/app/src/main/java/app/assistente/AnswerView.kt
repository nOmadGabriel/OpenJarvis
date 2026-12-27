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
        background = ui.shape(Palette.CARD, 28)
        clipToOutline = true
        isVerticalScrollBarEnabled = false
        visibility = View.GONE
    }

    fun show(answer: Research.Answer?) {
        if (answer === shown) return
        shown = answer
        web?.destroy()
        web = null
        removeAllViews()
        visibility = if (answer == null) View.GONE else View.VISIBLE
        if (answer == null) return
        scrollTo(0, 0)
        addView(
            ui.column(12).apply {
                setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18))
                addView(ui.text(answer.text, 17f))
                answer.suggestions?.let { addView(suggestions(it), ui.wide()) }
                if (!answer.fromAi) return@apply
                if (answer.sources.isEmpty()) {
                    addView(ui.text("Sem fontes: a IA respondeu sem pesquisar.", 14f, color = Palette.SOFT))
                } else {
                    addView(ui.heading("Fontes", 16f))
                    answer.sources.forEach { source ->
                        addView(
                            ui.text(source.title, 15f, 700, ui.accent).apply {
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
