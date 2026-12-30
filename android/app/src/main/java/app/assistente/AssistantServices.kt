package app.assistente

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.view.WindowManager

/**
 * Papel de assistente padrão. O Android mantém este serviço ativo e o libera para iniciar o
 * microfone em segundo plano, o que permite ouvir com a tela bloqueada e após reiniciar.
 */
class AssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        current = this
        // O assistente não precisa ver o conteúdo da tela.
        setDisabledShowContext(
            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT,
        )
        if (Prefs(this).enabled) VoiceService.start(this)
    }

    override fun onShutdown() {
        if (current === this) current = null
        super.onShutdown()
    }

    override fun onLaunchVoiceAssistFromKeyguard() = VoiceService.talk(this)

    companion object {
        const val STRIP = "faixa"

        // O Android mantém um só serviço de assistente vivo; onShutdown o solta.
        @SuppressLint("StaticFieldLeak")
        private var current: AssistantService? = null

        /** Mostra a faixa por cima do app aberto. Só o assistente padrão pode. */
        fun showStrip() {
            val service = current ?: return Diary.add("Faixa: o app não é o assistente padrão")
            runCatching { service.showSession(Bundle().apply { putBoolean(STRIP, true) }, 0) }.onFailure { Diary.problem("Faixa não abriu", it) }
        }
    }
}

/** Chamado pelo atalho de assistente (botão ou gesto) para começar a ouvir, ou pelo próprio app para mostrar a faixa. */
class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = Session(this)

    private class Session(context: Context) : VoiceInteractionSession(context) {
        private val main = Handler(Looper.getMainLooper())
        private var strip: StripView? = null
        private var until = 0L

        private val tick = object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                // Depois da fala, o que foi entendido ainda fica um instante.
                if (Status.current.stage == Status.Stage.LISTENING) until = now + LINGER_MS
                if (now > until || Status.home) return hide()
                strip?.refresh()
                main.postDelayed(this, 50)
            }
        }

        private fun wanted() = Prefs(context).cueStrip && !Status.home && !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

        override fun onPrepareShow(args: Bundle?, showFlags: Int) = setUiEnabled(wanted())

        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            val asked = args?.getBoolean(AssistantService.STRIP) == true
            if (!asked) VoiceService.talk(context)
            if (!wanted()) return finish()
            // Sem foco: o app de baixo segue com o teclado e os toques.
            window?.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            StripView(Ui(context, Prefs(context))).let {
                strip = it
                setContentView(it)
            }
            if (asked) Diary.add("Faixa na tela")
            until = SystemClock.elapsedRealtime() + START_MS
            main.removeCallbacks(tick)
            main.post(tick)
        }

        override fun onComputeInsets(outInsets: Insets) {
            super.onComputeInsets(outInsets)
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            outInsets.touchableRegion.setEmpty()
        }

        override fun onHide() {
            main.removeCallbacks(tick)
            super.onHide()
        }

        override fun onDestroy() {
            main.removeCallbacks(tick)
            super.onDestroy()
        }
    }

    private companion object {
        const val START_MS = 3_000L
        const val LINGER_MS = 900L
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
