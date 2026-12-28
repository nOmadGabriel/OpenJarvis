package app.assistente

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Papel de assistente padrão. O Android mantém este serviço ativo e o libera para iniciar o
 * microfone em segundo plano, o que permite ouvir com a tela bloqueada e após reiniciar.
 */
class AssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        // O assistente não precisa ver o conteúdo da tela.
        setDisabledShowContext(
            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT,
        )
        if (Prefs(this).enabled) VoiceService.start(this)
    }

    override fun onLaunchVoiceAssistFromKeyguard() = VoiceService.talk(this)
}

/** Chamado pelo atalho de assistente (botão ou gesto): começa a ouvir e fecha a própria janela. */
class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = Session(this)

    private class Session(context: Context) : VoiceInteractionSession(context) {
        override fun onPrepareShow(args: Bundle?, showFlags: Int) = setUiEnabled(false)

        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            VoiceService.talk(context)
            finish()
        }
    }
}

/** O Android exige um reconhecedor declarado pelo assistente; a transcrição usa o do sistema. */
class StubRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, callback: Callback?) {
        runCatching { callback?.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onStopListening(callback: Callback?) = Unit

    override fun onCancel(callback: Callback?) = Unit
}

/** Dá acesso às sessões de mídia e anota as músicas do Spotify que tocam. As notificações são ignoradas. */
class MediaAccessService : NotificationListenerService() {
    private var watched: MediaController? = null
    private val sessions by lazy { getSystemService(MediaSessionManager::class.java) }
    private val changed = MediaSessionManager.OnActiveSessionsChangedListener { watch(it.orEmpty()) }
    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = note()
        override fun onPlaybackStateChanged(state: PlaybackState?) = note()
        override fun onSessionDestroyed() = watch(emptyList())
    }

    override fun onListenerConnected() {
        val me = ComponentName(this, MediaAccessService::class.java)
        runCatching {
            sessions.addOnActiveSessionsChangedListener(changed, me)
            watch(sessions.getActiveSessions(me))
        }
    }

    override fun onListenerDisconnected() = release()

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        sessions.removeOnActiveSessionsChangedListener(changed)
        watch(emptyList())
    }

    private fun watch(all: List<MediaController>) {
        val next = all.firstOrNull { it.packageName == MusicController.SPOTIFY }
        if (next != null && next.sessionToken == watched?.sessionToken) return
        watched?.unregisterCallback(callback)
        watched = next
        next?.registerCallback(callback)
        note()
    }

    private fun note() {
        val session = watched ?: return
        if (session.playbackState?.state != PlaybackState.STATE_PLAYING || !Prefs(this).learnMusic) return
        val data = session.metadata ?: return
        MusicMemory(this).heard(
            MusicController.trackId(session) ?: return,
            data.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            data.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
        )
    }
}
