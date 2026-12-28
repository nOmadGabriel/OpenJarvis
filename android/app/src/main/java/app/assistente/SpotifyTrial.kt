package app.assistente

import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Experimenta, um por um, os jeitos de fazer o Spotify tocar e anota qual funcionou neste celular. */
class SpotifyTrial(private val context: Context, private val music: MusicController) {
    private class Way(val name: String, val run: () -> Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val link = SpotifyLink(context)
    private val notes = mutableListOf<String>()

    fun start(update: (String) -> Unit, done: () -> Unit) {
        fun note(text: String) {
            notes += text
            update(notes.joinToString("\n"))
        }
        note("Teste do Spotify ${music.spotifyVersion() ?: "não encontrado"}")
        note("Controle de música: ${yes(music.hasAccess())}, assistente: ${yes(ClockControl.canOpenApps(context))}")
        if (music.spotifyVersion() == null) return done()
        link.connect { answer ->
            note("Ligação direta: $answer")
            next(ways().iterator(), 1, ::note) {
                link.close()
                note("Fim do teste")
                done()
            }
        }
    }

    private fun ways(): List<Way> {
        val first = Command.Play("Tempo Perdido Legião Urbana", "Tempo Perdido", "Legião Urbana")
        val second = Command.Play("Que País é Esse Legião Urbana", "Que País é Esse", "Legião Urbana")
        return listOf(
            Way("Direta, pela busca") { control(link.controller) { it.playFromSearch(first.query, music.details(first)) } },
            Way("Direta, pelo endereço") { control(link.controller) { it.playFromUri(Uri.parse(TRACK), null) } },
            Way("Abrir a busca") { music.openSearch(second) },
            Way("Sessão, pela busca") { control(music.spotify()) { it.playFromSearch(first.query, music.details(first)) } },
            Way("Sessão, pelo endereço") { control(music.spotify()) { it.playFromUri(Uri.parse(TRACK), null) } },
            Way("Abrir o endereço") { view(TRACK) },
            Way("Abrir o endereço com play") { view("$TRACK:play") },
            Way("Abrir um álbum") { view(ALBUM) },
            Way("Abrir um álbum e dar play") {
                view(ALBUM).also { main.postDelayed({ control(session()) { it.play() } }, 3_000) }
            },
        )
    }

    private fun next(ways: Iterator<Way>, number: Int, note: (String) -> Unit, done: () -> Unit) {
        control(session()) { it.pause() }
        if (!ways.hasNext()) return done()
        val way = ways.next()
        main.postDelayed({
            val sent = way.run()
            val began = SystemClock.elapsedRealtime()
            val check = object : Runnable {
                override fun run() {
                    val playing = session()?.playbackState?.state == PlaybackState.STATE_PLAYING
                    val time = SystemClock.elapsedRealtime() - began
                    if (sent && !playing && time < WAY_MS) return main.postDelayed(this, 250).let { }
                    val track = session()?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                    note("$number. ${way.name}: " + if (!sent) "não deu para pedir" else if (playing) "TOCOU $track" else "não tocou (em $track)")
                    // Um instante tocando, para a pessoa também ouvir.
                    main.postDelayed({ next(ways, number + 1, note, done) }, if (playing) 2_000 else 0)
                }
            }
            main.postDelayed(check, 250)
        }, 1_500)
    }

    private fun session() = music.spotify() ?: link.controller

    private fun control(session: MediaController?, what: (MediaController.TransportControls) -> Unit) =
        session != null && runCatching { what(session.transportControls) }.isSuccess

    private fun view(address: String) = runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(address)).setPackage(MusicController.SPOTIFY)
                .putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess

    private fun yes(value: Boolean) = if (value) "sim" else "não"

    private companion object {
        const val WAY_MS = 7_000L
        // Exemplos da documentação do Spotify: a faixa "Cut To The Feeling" e o álbum "She's So Unusual".
        const val TRACK = "spotify:track:11dFghVXANMlKmJXsNCbNl"
        const val ALBUM = "spotify:album:0sNOF9WDwhWunNAHPD3Baj"
    }
}
