# Assistente para Android

Assistente de voz pessoal que roda no celular, sem depender do PC. Esta é a versão 0.24, feita
para responder a uma pergunta: dá para conversar com ele com a tela bloqueada?

## O que já faz

- Espera "Hey Jarvis" no próprio aparelho, ou só o nome escolhido, depois que a pessoa o grava 5 vezes em Ajustes. Com a tela apagada, ainda falta confirmar em celulares reais.
- Transcreve a fala em português e responde em voz alta.
- Entende comandos simples: hora, data, tocar uma busca no Spotify, pausar, continuar, próxima,
  anterior e "que música é essa?".
- Marca compromissos no Google Agenda do celular ("marque dentista na quinta às 15h"), sempre com
  confirmação por voz, também os que se repetem ("terapia toda terça às 18h até junho"), e lê todos os compromissos de um dia. O "relatório do dia"
  inclui os que já passaram.
- Remarca e desmarca compromissos ("remarque o dentista para sexta às 16h", "adie a reunião em uma hora", "cancele o dentista"),
  só com o celular desbloqueado e depois de um "sim". Se o compromisso se repete, remarca só o dia pedido e
  pergunta se é para desmarcar só um ou todos os seguintes.
- Tem um bloco de notas próprio, com notas independentes de dois tipos: nota, de texto livre ("crie uma nota chamada ideias"), e
  lista, com um item embaixo do outro ("crie uma lista de compras"). Criada por voz, ela abre na tela e vai sendo preenchida.
  Também continua ("anote levar passaporte na nota viagem"), lê ("leia a lista de compras"), apaga e envia uma cópia para outro
  app. O Android não deixa ler o Google Keep nem o Samsung Notes.
- Lê as notas sozinho na hora marcada ("leia minhas notas todo dia às 8h"), com a tela bloqueada e no silencioso, pelo som do
  despertador. No Não perturbe ou em ligação, só deixa um aviso.
- Usa o relógio do celular: marca alarmes ("me acorde amanhã às 6h30", "alarme de segunda a sexta às 7h"), inicia timers, diz qual
  é o próximo alarme e desliga ou adia o que está tocando.
- Muda o volume da mídia, do alarme e do toque ("aumenta o volume", "volume em 50%", "mudo").
- Abre os apps instalados pelo nome ("abra o WhatsApp"), com o celular desbloqueado.
- Pesquisa sem palavra obrigatória ("me traga informações sobre abelhas", "queria entender a inflação"): o que tem assunto e não é um comando do
  celular vira pergunta. Na dúvida, pergunta antes; no visual Consultório, pergunta sempre que a pesquisa não foi pedida às claras.
- Pesquisa e explica assuntos com o Gemini, com a Pesquisa Google se a chave permitir ou com a Wikipédia: responde curto, oferece aprofundar e
  mostra as fontes. Cada pessoa usa a própria chave.
- Tem três visuais, em Ajustes > Aparência: o anel luminoso (Futurista), o Consultório e a Coruja no galho, que cochila,
  ouve, folheia livros, escreve no quadro e prepara a resposta no caldeirão. A cor é de cada pessoa.
- Fala com a voz do celular ou com vozes que rodam no próprio aparelho, em Ajustes > Voz: três brasileiras, Clarice, Otávio
  e Vitor (62 MB), e outras 10 (129 MB). Cada pacote é baixado uma vez. Voz e velocidade são de cada visual.
- Guarda o histórico da conversa.
- Modo de teste, em Ajustes > Testes e medições: um diário só no aparelho com o que ele ouviu, entendeu e quanto demorou, um roteiro de testes por
  versão (`Script`, em `Report.kt`) e um relatório para copiar. Títulos e textos de notas, agenda e alarmes viram "•"; no Consultório, todas as frases somem.
- Mede bateria, ativações e tempo de resposta em Ajustes > Testes e medições.

Ainda não tem modelo de IA no aparelho.

## Privacidade

- O áudio da espera pela ativação não sai do aparelho.
- O app usa a internet só para pesquisar e para baixar as vozes. Com as vozes do app, nada do que ele fala sai do aparelho. O texto da pergunta e a conversa sobre o assunto vão para o
  Google, que no plano grátis pode usá-los para melhorar produtos. Agenda, histórico e música não vão.
- A chave do Gemini é digitada no app e fica cifrada no celular. Nunca a coloque no repositório.
- Depois da ativação, a transcrição usa primeiro o reconhecedor do sistema, que é mais rápido. O app pede para
  ele não usar a internet, mas o Android não garante isso. Se ele falhar, passa para o que roda no aparelho e, por
  último, para o do sistema com internet. No visual Consultório, o que roda no aparelho vem primeiro.
- A lista de apps instalados serve só para abri-los e não sai do aparelho.
- A agenda é lida e gravada pela permissão do Android, sem senha do Google. Com a tela bloqueada, ler
  em voz alta vem desligado.
- Nenhum áudio é guardado. As gravações que ensinam o nome viram números e são descartadas em seguida. O histórico guarda só o texto dos últimos 200 pedidos, fica no celular e
  pode ser apagado ou desligado em Ajustes. O acesso a notificações serve só para controlar a música.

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

O Spotify só toca sozinho quando recebe o endereço exato da música. Para descobrir o endereço, o app envia o nome da música e do
artista a um catálogo público (Deezer ou iTunes) e ao [ListenBrainz](https://listenbrainz.org), e abre o endereço como um link.
Sem endereço, abre a busca no Spotify para a pessoa tocar no resultado.
Também só toca com a tela dele à vista: com o celular bloqueado, o app pede o desbloqueio e toca em seguida. Pausar, continuar e trocar de faixa não precisam.

Os catálogos têm pouca música brasileira recente. Por isso o app também anota, só no aparelho, as músicas que tocam no Spotify (código,
nome e artista) e liga o pedido que falhou à música que a pessoa escolheu. "Aprender músicas", em Ajustes, desliga e apaga.

## Licenças

As letras são a [Nunito](https://github.com/googlefonts/nunito), a Alegreya, a Macondo e a Grandstander, sob a licença
OFL 1.1. Os textos das licenças vão dentro do app.

As vozes brasileiras são do [Phonon 40M](https://huggingface.co/gradium/phonon-40m-pt), da Gradium, com licença CC BY-NC 4.0
(só uso não comercial). A biblioteca `libptts_ffi.so` foi compilada sem mudanças de
[xn-ptts](https://github.com/gradium-ai/xn-ptts) 0.10.2 (MIT ou Apache 2.0), com `android/build.sh` e o NDK r27c.

As outras vozes são do [Supertonic 3](https://github.com/supertone-inc/supertonic), da Supertone: código MIT e modelo OpenRAIL-M, que
proíbe usos nocivos, como enganar pessoas. O app baixa o pacote convertido pelo
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) e confere o SHA-256. O pacote é aberto com o
[bzip2](https://central.sonatype.com/artifact/org.itadaki/bzip2), de Matthew Francis, sob a licença MIT.

O arquivo `nome.bin` resume, em números, fala em português do [FLEURS](https://huggingface.co/datasets/google/fleurs), do Google,
e do [Multilingual Spoken Words](https://mlcommons.org/datasets/multilingual-spoken-words/), da MLCommons, ambos CC BY 4.0. Ele não contém áudio.

Os modelos do [openWakeWord](https://github.com/dscripka/openWakeWord) são CC BY-NC-SA 4.0: só uso
não comercial. Por isso não ficam no repositório, e o APK gerado não pode ser vendido. Os áudios de
teste são vozes sintéticas geradas com o [Piper](https://github.com/OHF-Voice/piper1-gpl).
