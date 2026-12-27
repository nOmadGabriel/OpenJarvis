# Assistente para Android

Assistente de voz pessoal que roda no celular, sem depender do PC. Esta é a versão 0.1, feita
para responder a uma pergunta: dá para conversar com ele com a tela bloqueada?

## O que já faz

- Espera "Hey Jarvis" no próprio aparelho. Com a tela apagada, ainda falta confirmar em celulares reais.
- Transcreve a fala em português e responde em voz alta.
- Entende comandos simples: hora, data, tocar uma busca no Spotify, pausar, continuar, próxima,
  anterior e "que música é essa?".
- Mede bateria, ativações e tempo de resposta.

Ainda não tem modelo de IA, agenda nem pesquisa na web.

## Privacidade

- O app não tem permissão de internet. O áudio da espera pela ativação não sai do aparelho.
- Depois da ativação, a transcrição usa o reconhecedor do Android. Se o português não estiver
  baixado, ele pode enviar a fala à internet. A tela mostra qual foi usado.
- Nenhuma fala é gravada. O acesso a notificações serve só para controlar a música.

## Compilar

Requer JDK 17 ou superior, Gradle 8.14 e o Android SDK 36.

```bash
cd android
gradle testDebugUnitTest lintDebug assembleDebug
```

O APK sai em `app/build/outputs/apk/debug/`. O build baixa os modelos de ativação e confere o SHA-256.

## Música

O controle usa os comandos de mídia do Android. A API do Spotify não é usada porque a
[política deles](https://developer.spotify.com/policy) proíbe controle por voz.

## Licenças

Os modelos do [openWakeWord](https://github.com/dscripka/openWakeWord) são CC BY-NC-SA 4.0: só uso
não comercial. Por isso não ficam no repositório, e o APK gerado não pode ser vendido. Os áudios de
teste são vozes sintéticas geradas com o [Piper](https://github.com/OHF-Voice/piper1-gpl).
