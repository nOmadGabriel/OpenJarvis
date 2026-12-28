package app.assistente

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.service.media.MediaBrowserService

/**
 * Liga no serviço de música do Spotify, o mesmo caminho dos carros e relógios. Se ele aceitar, dá para pedir a música
 * sem abrir a tela. O Spotify escolhe de quem aceita, então isto pode falhar.
 */
class SpotifyLink(private val context: Context) {
    private var browser: MediaBrowser? = null

    var controller: MediaController? = null
        private set

    /** Chama [done] uma vez, com o que aconteceu, na thread principal. */
    fun connect(done: (String) -> Unit) {
        close()
        val service = context.packageManager
            .queryIntentServices(Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(MusicController.SPOTIFY), 0)
            .firstOrNull()?.serviceInfo ?: return done("serviço não encontrado")
        val main = Handler(Looper.getMainLooper())
        var waiting = true
        fun finish(result: String) {
            if (!waiting) return
            waiting = false
            main.removeCallbacksAndMessages(null)
            if (controller == null) close()
            done(result)
        }
        val callback = object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                if (!waiting) return
                controller = runCatching { browser?.sessionToken?.let { MediaController(context, it) } }.getOrNull()
                finish(if (controller == null) "ligou, mas sem controle" else "aceitou")
            }

            override fun onConnectionFailed() = finish("recusou")

            override fun onConnectionSuspended() {
                controller = null
            }
        }
        main.postDelayed({ finish("não respondeu") }, CONNECT_MS)
        runCatching {
            browser = MediaBrowser(context, ComponentName(service.packageName, service.name), callback, null).also { it.connect() }
        }.onFailure { finish("erro: ${it.javaClass.simpleName}") }
    }

    fun close() {
        controller = null
        browser?.let { runCatching { it.disconnect() } }
        browser = null
    }

    private companion object {
        const val CONNECT_MS = 4_000L
    }
}
