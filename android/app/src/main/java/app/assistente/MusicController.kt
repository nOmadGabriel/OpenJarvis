package app.assistente

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.provider.MediaStore
import android.view.KeyEvent

/**
 * Controla a música com os comandos de mídia do Android, que servem para qualquer player.
 * Não usa a API do Spotify, cuja política proíbe controle por voz.
 */
class MusicController(private val context: Context) {
    private val access = ComponentName(context, MediaAccessService::class.java)

    fun hasAccess() = runCatching { sessions() }.isSuccess

    fun pause() = key(KeyEvent.KEYCODE_MEDIA_PAUSE)

    fun resume() = key(KeyEvent.KEYCODE_MEDIA_PLAY)

    fun next() = key(KeyEvent.KEYCODE_MEDIA_NEXT)

    fun previous() = key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    /** Abre o Spotify já com a busca. Ele mostra o resultado, mas não toca sozinho. */
    fun openSearch(order: Command.Play): Boolean {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(SPOTIFY)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(SearchManager.QUERY, order.query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    /** Abre uma música pelo endereço, como um link; o Spotify começa a tocar. */
    fun openTrack(address: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address))
            .setPackage(SPOTIFY)
            .putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun spotifyVersion(): String? = runCatching { context.packageManager.getPackageInfo(SPOTIFY, 0).versionName }.getOrNull()

    data class Track(val title: String, val artist: String?, val playing: Boolean)

    /** Faixa que está tocando ou, se nada toca, a pausada. Nulo sem player ou sem permissão. */
    fun track(): Track? = runCatching { sessions() }.getOrDefault(emptyList()).mapNotNull { session ->
        session.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.let { title ->
            Track(
                title,
                session.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() },
                session.playbackState?.state == PlaybackState.STATE_PLAYING,
            )
        }
    }.let { tracks -> tracks.firstOrNull { it.playing } ?: tracks.firstOrNull() }

    fun nowPlaying(): String? = track()?.takeIf { it.playing }
        ?.let { if (it.artist == null) it.title else "${it.title}, de ${it.artist}" }

    fun spotify(): MediaController? =
        runCatching { sessions() }.getOrDefault(emptyList()).firstOrNull { it.packageName == SPOTIFY }

    private fun sessions(): List<MediaController> {
        val manager = context.getSystemService(MediaSessionManager::class.java)
        return manager.getActiveSessions(access)
    }

    private fun key(code: Int) {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    companion object {
        const val SPOTIFY = "com.spotify.music"

        /** O código da faixa no Spotify, se ele o informar ao Android. */
        fun trackId(session: MediaController): String? = session.metadata?.let { data ->
            MusicMemory.id(data.getString(MediaMetadata.METADATA_KEY_MEDIA_ID))
                ?: MusicMemory.id(data.getString(MediaMetadata.METADATA_KEY_MEDIA_URI))
        }
    }
}
