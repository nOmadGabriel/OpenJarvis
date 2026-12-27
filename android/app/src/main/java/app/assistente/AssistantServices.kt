package app.assistente

import android.content.Context
import android.content.Intent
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

/** Existe só para dar acesso às sessões de mídia. As notificações são ignoradas. */
class MediaAccessService : NotificationListenerService()
