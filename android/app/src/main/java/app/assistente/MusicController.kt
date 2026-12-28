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
import android.os.Bundle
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

    /** Diz ao player o que é o pedido. Há relatos de que, sem isso, o Spotify só mostra a busca. */
    fun details(order: Command.Play, asSong: Boolean = false) = Bundle().apply {
        val song = order.song ?: order.query.takeIf { asSong && order.artist == null }
        val focus = when {
            song != null -> "vnd.android.cursor.item/audio"
            order.artist != null -> MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE
            else -> "vnd.android.cursor.item/*"
        }
        putString(MediaStore.EXTRA_MEDIA_FOCUS, focus)
        song?.let { putString(MediaStore.EXTRA_MEDIA_TITLE, it) }
        order.artist?.let { putString(MediaStore.EXTRA_MEDIA_ARTIST, it) }
    }

    /** Abre o Spotify já com a busca. */
    fun openSearch(order: Command.Play, asSong: Boolean = false): Boolean {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(SPOTIFY)
            .putExtras(details(order, asSong))
            .putExtra(SearchManager.QUERY, order.query)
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
    }
}
