# ADR 0016 — Player de vídeo com streaming criptográfico

**Status:** Aceita (M11, 2026-12-22). O usuário aprovou D1–D4, todas na
opção A, em 2026-12-22, antes de qualquer código, conforme `CLAUDE.md`,
seção "Antes de qualquer alteração", item 4. Implementa a opção A do
ADR 0005 (agora aceito). As "Escolhas de implementação" derivam dessas
decisões e dos detalhes fixos da spec e do ADR 0005; não mudam nenhuma
decisão aprovada.

## Contexto e escopo

O M10 terminou no merge `6c7c1a5`. Vídeos da galeria não tinham ação. O
formato v1 (ADR 0002/0008) já oferece canal seekable decifrado por
segmentos de 64 KiB (`VaultObjectStore.openSeekableChannel`). O M11 liga
esse canal ao Media3: reprodução sob demanda, seek, detecção de corrupção,
codec incompatível e ciclo de vida.

Fora do escopo (spec 9.5): ações de mover para pasta e excluir no player
ficam para o M12 e o M13. Esquema do banco v2 e formato cifrado v1
preservados.

Fatos verificados antes da implementação (Google Maven, AARs e bytecode,
2026-12-22): `androidx.media3` 1.11.2 é a estável mais recente (1.12.0
está em rc02). `media3-common` declara `ACCESS_NETWORK_STATE`;
`media3-exoplayer` declara `ACCESS_NETWORK_STATE` e `WAKE_LOCK`.
`DefaultLoadControl.Builder` 1.11.2 tem perfis separados para reprodução
local e streaming; `setBufferDurationsMs` e
`setPrioritizeTimeOverSizeThresholds` gravam os dois perfis, e um
`setTargetBufferBytes` explícito vale para ambos. Toda a API de
`media3-ui-compose` e de `DataSource` é `@UnstableApi`.

## D1 — Interface

**A — Escolhida:** `media3-exoplayer` + `media3-ui-compose` 1.11.2, com
controles próprios em Material 3. Sem `media3-ui` (Views) e sem
`media3-ui-compose-material3`.

Dependências novas no runtime (diferença do `releaseRuntimeClasspath`):
`media3-common`, `-common-ktx`, `-container`, `-database`, `-datasource`,
`-decoder`, `-exoplayer`, `-extractor` e `-ui-compose` 1.11.2, Guava
33.3.1-android, `failureaccess` 1.0.2 e o `listenablefuture` vazio
(9999.0). Todos Apache 2.0. `media3-database` vem como dependência do
`media3-exoplayer`; o app não usa cache nem download, e o teste
`playbackWritesNoFile` confere que nenhum arquivo é criado.

## D2 — Permissões

**A — Escolhida:** `ACCESS_NETWORK_STATE` e `WAKE_LOCK` removidas no
manifesto do app com `tools:node="remove"`. A lista permitida da
`VerifyManifestPrivacyTask` não mudou (só `USE_BIOMETRIC` e a permissão de
assinatura do androidx.core), então o build falha se uma delas voltar.
O player usa `WAKE_MODE_NONE`; a tela fica acesa por `keepScreenOn` na
view da janela enquanto `isPlaying`. O `NetworkTypeObserver` do
`DefaultBandwidthMeter` trata o `SecurityException` de
`getActiveNetworkInfo` (verificado no bytecode antes da aprovação).

Verificado no aparelho: manifestos mesclados debug e release sem as duas
permissões; `SecurityPostureTest` confere que o pacote instalado não as
pede e que ambas estão negadas; toda a reprodução dos testes
(início, seeks, 4K a ~117 Mbps) funcionou sem elas, sem
`SecurityException` nem falha no logcat.

## D3 — Buffer

**A — Escolhida:** `DefaultLoadControl` explícito para os dois perfis:
`targetBufferBytes` de 32 MiB com `prioritizeTimeOverSizeThresholds =
false`, mínimo 5 s, máximo 30 s, início e retomada com 1 s
(`VideoPlaybackPolicy`). O limite em bytes prevalece sobre o mínimo em
tempo: com bitrate alto, o buffer fica abaixo de 5 s, mas nunca passa de
~32 MiB de amostras comprimidas no heap Java.

Medição no moto g86 (2026-12-22, `VideoBufferBenchmarkTest`, opt-in):
H.264 gerado no aparelho por `MediaCodec` a partir de ruído de luma, cifrado
no Vault do app de teste; 20 s de reprodução amostrados a cada 250 ms e 10
seeks aleatórios. O bitrate efetivo é o tamanho dividido pela duração (o
encoder passa do alvo pedido com ruído). "Heap" é a variação de memória
Java usada (inclui lixo ainda não coletado); "PSS", a variação do PSS do
processo (inclui buffers de decodificação).

| Vídeo | Alvo | Início ms | Alocador máx. | Buffer (mín.–máx.) | Travadas | Seek mediana / máx. ms | Heap | PSS |
|---|---|---|---|---|---|---|---|---|
| 1080p, 40 s, ~73 Mbps (365 MB) | 32 MiB | 474 | 32 MiB | 3,6–3,7 s | 0 | 329 / 456 | +71 MiB | +137 MiB |
| 2160p, 30 s, ~117 Mbps (441 MB) | 32 MiB | 507 | 33 MiB | 2,2–2,8 s | 0 | 497 / 582 | +73 MiB | +284 MiB |
| 2160p, 30 s, ~117 Mbps (comparação) | 16 MiB | 495 | 17 MiB | 1,0–1,7 s | 0 | 503 / 585 | +44 MiB | +259 MiB |
| 2160p, 30 s, ~117 Mbps (comparação) | 64 MiB | 502 | 65 MiB | 4,4–4,9 s | 0 | 479 / 582 | +108 MiB | +303 MiB |

Conclusão: **valores aprovados mantidos, sem ajuste.** A leitura local
decifrada (~300 MiB/s no ADR 0008) é muito mais rápida que o consumo, então
nenhum alvo travou. 32 MiB guarda 2,2 s de folga no pior caso medido;
16 MiB reduz a folga para ~1 s; 64 MiB dobra a memória sem melhorar início
nem seek. O `heapgrowthlimit` do aparelho é 384 MiB.

## D4 — Navegação

**A — Escolhida:** rota própria `VaultRoute.Player(VideoRef)`, em memória,
com um único vídeo, aberta ao tocar num vídeo da galeria. Sem
anterior/próxima; o visualizador continua pulando vídeos. Mesmas regras da
rota `Viewer`: chave fixa `player` no Navigation 3, `toString` sem dados,
nenhum ID em `Bundle`/`SavedStateHandle`/`rememberSaveable`, e o bloqueio
descarta a rota (`VaultNavigator.reset`). Um pedido de foto ou vídeo com
uma rota de tela cheia aberta é ignorado. Sem barra/rail.

## Escolhas de implementação

### Leitura (ADR 0005, opção A)

- `EncryptedVideoReader` (`data/video`): a cada `open` fecha o canal
  anterior e abre um novo pelo `VaultObjectStore.openSeekableChannel`;
  posição e tamanho são do texto claro; o seek é o `position()` do canal do
  Tink, que decifra e autentica só os segmentos tocados. `open` devolve o
  restante do objeto ou o `length` pedido, se menor; posição além do fim é
  `DataSourceException(ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)`; posição
  igual ao fim lê `END_OF_INPUT`. Fim antecipado do canal vira
  `EOFException` (o tamanho é autenticado).
- `VaultDataSource` (`BaseDataSource`, não rede) só adapta o leitor e
  informa os eventos de transferência. A fábrica fica presa a um item e a
  uma geração da sessão; a URI entregue ao Media3 é opaca e fixa
  (`vault://video`), sem ID nem nome físico.
- Cada `open` e cada `read` conferem geração e desbloqueio; a cifra é obtida
  dentro de `session.withKeys` só se a geração ainda for a capturada. Com o
  Vault bloqueado, o canal é fechado e `VideoSessionClosedException` é
  lançada. `close()` é idempotente e fecha o canal; o cancelamento de um
  carregamento pelo Media3 termina em `close()`, e leituras depois disso
  falham.
- Sem `CacheDataSource`/`SimpleCache` e sem arquivo decifrado. A sonda de
  tamanho do canal (ADR 0008) decifra o segmento 0 a cada `open`
  (~0,6 ms medidos no M3).

### Erros

- `VideoLoadErrorPolicy`: herda o `DefaultLoadErrorHandlingPolicy` e devolve
  `C.TIME_UNSET` (sem nova tentativa) quando a cadeia de causas contém
  `VaultCryptoException`, qualquer `StorageException` (inclui objeto
  ausente) ou `VideoSessionClosedException`. Outros erros de E/S seguem o
  padrão do Media3 (nova tentativa imediata, depois espera crescente).
- `VideoErrors.classify`: falha do Vault na cadeia de causas → "não foi
  possível ler o vídeo"; códigos de decoder/contêiner
  (`DECODER_INIT_FAILED`, `DECODER_QUERY_FAILED`,
  `DECODING_FORMAT_UNSUPPORTED`, `DECODING_FORMAT_EXCEEDS_CAPABILITIES`,
  `PARSING_CONTAINER_UNSUPPORTED`) → "formato não suportado neste
  aparelho"; o resto → "não foi possível ler o vídeo".
- O ExoPlayer não gera erro quando nenhuma faixa de vídeo é suportada
  (reproduziria só o áudio ou terminaria vazio). O listener confere as
  faixas em `onTracksChanged` e em `READY`/`ENDED`: sem faixa de vídeo
  suportada (aceitando "excede capacidades", que falha depois como erro de
  decoder), o player é parado e o resultado é "não suportado".
- Mensagens em `strings.xml`, sem detalhe da causa. O log do Media3 fica
  desligado (`Log.setLogLevel(LOG_LEVEL_OFF)`) desde a criação do
  `AppContainer`.

### Player e ciclo de vida

- `SessionVideoPlayer` (`AppContainer.videos`) resolve o item em IO
  (tipo `VIDEO`, status `READY`) e cria na main thread um `ExoPlayer` com
  `ProgressiveMediaSource` (`DefaultExtractorsFactory`), a política de
  carga e de erro acima, `AudioAttributes` `USAGE_MEDIA`/
  `AUDIO_CONTENT_TYPE_MOVIE` com foco de áudio, pausa quando o fone é
  desconectado (`setHandleAudioBecomingNoisy`) e `WAKE_MODE_NONE`. Sem
  `MediaSession`, notificação, serviço ou reprodução em segundo plano.
- `PlayerViewModel` (escopo da entrada) é o único dono do player:
  sobrevive à rotação; é liberado ao fechar, voltar, bloquear (mudança de
  geração observada) e em `onCleared`. Um player criado para uma geração
  que já mudou é liberado na hora. Uma falha libera o player; "Tentar
  novamente" só aparece para vídeo ilegível.
- O bloqueio em `onStop` (ADR 0009) libera o player ao sair do app.

### Tela e controles

- `PlayerScreen`: superfície (`PlayerSurface` com `resizeWithContentScale`
  e cortina preta até o primeiro quadro), fechar, bloquear, indicador de
  carregamento e os controles: reproduzir/pausar, barra de seek com
  posição/duração (o seek acontece ao soltar), silenciar e tela cheia.
  Todos com descrição acessível; a barra anuncia "posição de duração".
- Os state holders do `media3-ui-compose` são criados por wrappers que
  observam o player com `Dispatchers.Main.immediate` (inclusive a limpeza
  no cancelamento). No app isso equivale ao contexto de efeitos do
  Compose; no teste de rotação, o dispatcher de teste do Compose retomou um
  observador cancelado na thread da instrumentação e o Media3 recusou o
  acesso. Pelo mesmo motivo, o `ContentFrame` do Media3 foi substituído
  pelo equivalente com a observação fixada na main thread.
- Enquanto a rota está na tela, `volumeControlStream = STREAM_MUSIC`
  (teclas de volume no canal de mídia); ao sair, o valor anterior volta.
  Tela cheia (`PlayerChrome`, correções 1 e 2 após o teste manual):
  - O player abre em tela cheia: barras do sistema escondidas
    (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`) e sobreposição do app
    (fechar/bloquear e controles) visível. Em tela cheia, reproduzindo e
    sem dedo na tela, a sobreposição some 2 s depois do último toque; o
    temporizador roda em `Dispatchers.Main.immediate` (tempo real).
  - Um pedido de reprodução do usuário (`playWhenReady` → `true` com
    `PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST`) volta à tela cheia com a
    sobreposição visível; nova carga, foco de áudio e fim da mídia não
    contam.
  - Toque na zona central (metade do meio da largura e da altura) pausa e
    mostra a sobreposição e as barras do sistema (sai da tela cheia). A
    ação acessível do vídeo é a mesma ("Pausar e mostrar controles" ou
    "Mostrar controles"); fora da tela cheia e pausado, não há ação.
  - Toque fora do centro, em tela cheia, mostra ou esconde a sobreposição.
  - O botão de tela cheia continua: entrar esconde a sobreposição na hora;
    sair mostra barras e sobreposição, sem ocultação automática.
  - Carregamento e falhas sempre mostram a sobreposição; falhas mostram as
    barras do sistema.
  - O estado (dois booleanos, sem dado privado) sobrevive à rotação.
- `@OptIn(UnstableApi::class)` (androidx.annotation) nas classes e funções
  que usam a API instável; lint continua com `UnsafeOptInUsageError`
  ativo.

## Validação

JVM (`data/video`, `feature/video`, navegação):
- `EncryptedVideoReaderTest`: objetos Tink reais com segmentos de 64 KiB;
  abrir numa posição, tamanho do texto claro, leituras limitadas
  atravessando fronteiras de segmento, 25 seeks com canal novo e fechamento
  do anterior, comprimento além do fim, posição no fim e além do fim,
  segmento corrompido (falha só onde é lido; segmentos seguintes legíveis),
  sessão bloqueada antes e entre leituras, geração antiga após novo
  desbloqueio, `close` idempotente e reabertura, fechamento por outra
  thread, objeto ausente e nenhum arquivo criado.
- `VideoPlaybackPolicyTest`, `VideoErrorsTest`: falhas fatais (inclusive
  embrulhadas e cadeia sem fim), valores do buffer, códigos e faixas.
- `PlayerViewModelTest`: uma abertura por geração, liberação única,
  bloqueio, bloqueio durante a abertura, player de geração antiga, sessão
  já bloqueada, falha e nova tentativa, callback atrasado, não suportado
  sem nova tentativa, erro de abertura.
- `VaultNavigatorTest`: rota do player, pedidos repetidos, bloqueio e
  `toString` sem ID.

Aparelho (moto g86, Android 17, usuário 0), com MP4 gerado por
`MediaCodec` e cifrado de verdade no Vault do app de teste:
- `EncryptedVideoPlaybackTest`: 48 MB a 16 Mbps chega a `READY` em 215 ms
  tendo lido 4 MB; após 3 s ainda não leu o arquivo inteiro; 10 seeks;
  pausar/retomar. Segmento corrompido → "ilegível" com
  `AuthenticationFailed` na causa e nenhuma abertura nova em 2 s. Codec
  `avc1` adulterado → "não suportado". Vídeo de 2 min (53 MB) com 5 seeks:
  heap de 3 para 34 MiB, PSS de 97 para 150 MiB. Nenhum arquivo novo em
  cache, `files`, `no_backup`, cache externo ou arquivos externos. Bloqueio
  com o player aberto: a próxima leitura falha com sessão fechada.
- `VaultDataSourceTest`: adaptador com `DataSpec` real (faixa, URI opaca,
  eventos de transferência, fora do intervalo, sessão bloqueada) e política
  de nova tentativa com `LoadErrorInfo` real.
- `PlayerFlowTest`: galeria → player; abre em tela cheia, controles somem
  após ~2 s reproduzindo, toque fora do centro os mostra e eles somem de
  novo, toque no centro pausa e mostra controles e barras (e eles ficam
  enquanto pausado), reproduzir volta à tela cheia, botão de tela cheia;
  silenciar, `keepScreenOn` só durante a
  reprodução, teclas de volume no canal de mídia; voltar libera o player e
  restaura o canal de volume; rotação mantém o mesmo player, a posição e
  a tela cheia com a sobreposição escondida, sem o ID no `Bundle`;
  bloquear pelo botão e pelo sistema libera o player;
  vídeo corrompido e vídeo sem faixa suportada mostram as mensagens
  genéricas e podem ser fechados.
- `SecurityPostureTest`: `ACCESS_NETWORK_STATE` e `WAKE_LOCK` não pedidas e
  negadas.
- No logcat: pedido de foco de áudio com `USAGE_MEDIA/CONTENT_TYPE_MOVIE`;
  nenhuma linha do app com URI, nome ou caminho. Aparecem negações SELinux
  de leitura de uma propriedade de fornecedor (`vendor_mot_media_prop`)
  pelas bibliotecas de codec do sistema, fora do controle do app.

### Resultados em 2026-12-22

- JVM (`testDebugUnitTest`): 452 testes, zero falhas; 39 novos neste
  milestone (leitor 14, política 5, erros 4, ViewModel 12, navegação 4).
- `./gradlew spotlessCheck check assembleRelease`: sucesso. Lint sem
  problemas; relatórios de manifesto debug e release com zero problemas e só
  `USE_BIOMETRIC` e a permissão de assinatura; manifestos mesclados em
  `app/build/intermediates/merged_manifests/` sem `ACCESS_NETWORK_STATE`,
  `WAKE_LOCK` ou `INTERNET`.
- `./gradlew connectedDebugAndroidTest` (moto g86, usuário 0, adb do SDK):
  138 testes, zero falhas, quatro benchmarks opt-in pulados (os três
  anteriores e `VideoBufferBenchmarkTest`). Antes da suíte completa, duas
  falhas foram corrigidas: a asserção do teste da política (o Media3 devolve
  atraso 0 na primeira nova tentativa) e o acesso ao player fora da main
  thread no teste de rotação (ver "Tela e controles").
- `VideoBufferBenchmarkTest`: as quatro execuções da tabela do D3.
- Vetores dourados `v1-keyset.bin` e `v1-object.bin`: byte a byte iguais
  ao commit anterior (SHA-256 conferido); `FormatV1CompatibilityTest`
  passou.
- Esquema do banco v2 inalterado; nenhuma migração.

### Correções após o teste manual (2026-12-22)

1. **Tela cheia não escondia a interface.** Ao tocar em "Tela cheia"
   durante o vídeo, só as barras do sistema sumiam; a linha
   fechar/bloquear e os controles continuavam na tela. Causa: o booleano de
   tela cheia alimentava apenas `SystemBars` e o ícone do botão; a
   sobreposição era sempre composta. Correção: `PlayerChrome` (tela cheia e
   sobreposição visível) substitui o booleano; entrar em tela cheia esconde
   a sobreposição, o toque no vídeo a alterna, sair a restaura. Nenhuma
   decisão D1–D4 mudou; voltar continua fechando o player.
   - Testes: `PlayerChromeTest` (JVM, 5); `PlayerFlowTest` ajustado. Com o
     `PlayerScreen` anterior, `controlsWorkAndBackReleasesThePlayer` e
     `rotationKeepsThePlayerWithoutSavingTheIdAndLockReleasesIt` falharam
     esperando a sobreposição sumir; com a correção, os 5 testes passaram.
   - Resultados: `./gradlew spotlessCheck check assembleRelease` com
     sucesso; JVM 457 testes, zero falhas; `connectedDebugAndroidTest`
     (moto g86, usuário 0) 138 testes, zero falhas, quatro benchmarks
     opt-in pulados. Manifestos mesclados debug e release só com
     `USE_BIOMETRIC` e a permissão de assinatura. Vetores dourados
     `v1-keyset.bin` e `v1-object.bin` iguais ao commit `98a635d`.
     Commit `0b9e727`.
2. **Abrir em tela cheia, ocultar controles e pausar pelo centro.** Pedido
   após o teste da correção 1: ao dar play, iniciar em tela cheia com os
   controles sumindo após 2 s; um toque perto do centro deve pausar e
   mostrar os controles e os botões de navegação do sistema. Antes, o
   player abria fora da tela cheia, os controles nunca sumiam sozinhos e o
   toque no vídeo só alternava a sobreposição em tela cheia. Correção:
   `PlayerChrome` passa a abrir em tela cheia e ganha pedido de reprodução,
   toque central, toque fora do centro e ocultação automática;
   `PlayerTapZone` define a zona central; `PlayerScreen` observa
   `isPlaying`, pedidos de reprodução e toques (passe `Initial`, sem
   consumir) e pausa no toque central. Nenhuma decisão D1–D4 mudou; voltar
   continua fechando o player.
   - Testes: `PlayerChromeTest` reescrito (JVM, 8); `PlayerFlowTest`
     reescrito para o novo fluxo. Com o código da correção 1,
     `opensInFullscreenAndControlsAutoHideWhilePlaying` falhou esperando as
     barras escondidas na abertura e
     `rotationKeepsThePlayerWithoutSavingTheIdAndLockReleasesIt` falhou
     esperando a ocultação automática; com a correção, os 5 testes
     passaram.
   - Resultados: `./gradlew spotlessCheck check assembleRelease` com
     sucesso; JVM 460 testes, zero falhas; `connectedDebugAndroidTest`
     (moto g86, usuário 0) 138 testes, zero falhas, quatro benchmarks
     opt-in pulados. Manifestos mesclados debug e release só com
     `USE_BIOMETRIC` e a permissão de assinatura. Vetores dourados iguais
     ao commit `98a635d`.

## Riscos e limitações

- Buffers do ExoPlayer, dos extractors e do decoder contêm texto claro em
  memória (amostras comprimidas até ~32 MiB e quadros decodificados);
  aceitável pelos não objetivos da spec (ADR 0005). Não há apagamento
  garantido dessas cópias.
- A medição de heap inclui lixo não coletado; o PSS inclui buffers de
  decodificação que crescem com a resolução (4K: ~+280 MiB).
- Formatos dependem dos decoders do aparelho. Áudio sem vídeo num item
  `VIDEO` é tratado como "não suportado".
- O `DefaultBandwidthMeter` continua registrando o observador de rede;
  sem a permissão, ele captura o `SecurityException` e não lê nada.
- Sem anterior/próxima, sem velocidade, sem legenda e sem miniatura no
  seek. Fora da tela cheia os controles ficam sempre visíveis. Toque
  central com o vídeo já pausado e fora da tela cheia não faz nada (não
  retoma).
- Instalação neste aparelho: havia um `dev.myvault` assinado com a chave
  debug do Windows (M10) no perfil de trabalho (usuário 11), inacessível ao
  `adb shell`; nenhum build desta máquina instalava no usuário 0. O usuário
  autorizou a desinstalação; como o `adb uninstall` falhou por falta de
  permissão no perfil, ele removeu o app no aparelho. Os testes rodaram no
  usuário 0.

## Referências

- ADRs 0002, 0005, 0006, 0008, 0009, 0010, 0013, 0014 e 0015.
- Assinaturas e manifestos do Media3 1.11.2 conferidos nos AARs do Google
  Maven (`javap`), não em documentação.
