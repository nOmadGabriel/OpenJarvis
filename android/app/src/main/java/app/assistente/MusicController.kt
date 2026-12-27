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
import android.provider.MediaStore
import android.view.KeyEvent

/**
 * Controla a música com os comandos de mídia do Android, que servem para qualquer player.
 * Não usa a API do Spotify, cuja política proíbe controle por voz.
 */
class MusicController(private val context: Context) {
    private val access = ComponentName(context, MediaAccessService::class.java)

    enum class PlayResult { SESSION, APP_OPENED, NOT_INSTALLED }

    fun hasAccess() = runCatching { sessions() }.isSuccess

    fun pause() = key(KeyEvent.KEYCODE_MEDIA_PAUSE)

    fun resume() = key(KeyEvent.KEYCODE_MEDIA_PLAY)

    fun next() = key(KeyEvent.KEYCODE_MEDIA_NEXT)

    fun previous() = key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    /** Pede a busca à sessão aberta do Spotify ou, sem ela, abre o app já com a busca. */
    fun play(query: String): PlayResult {
        val session = spotify()
        val canSearch = (session?.playbackState?.actions ?: 0) and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L
        if (session != null && canSearch) {
            session.transportControls.playFromSearch(query, null)
            return PlayResult.SESSION
        }
        return openSearch(query)
    }

    private fun openSearch(query: String): PlayResult {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(SPOTIFY)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(SearchManager.QUERY, query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            PlayResult.APP_OPENED
        } else {
            PlayResult.NOT_INSTALLED
        }
    }

    /** Título e artista do que está tocando, ou nulo se nada toca ou falta a permissão. */
    fun nowPlaying(): String? {
        val playing = runCatching { sessions() }.getOrDefault(emptyList())
            .firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: return null
        val title = playing.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return null
        val artist = playing.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        return if (artist.isNullOrBlank()) title else "$title, de $artist"
    }

    private fun spotify(): MediaController? =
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
