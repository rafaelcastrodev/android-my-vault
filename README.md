# Vault Android

Galeria privada de fotos e vídeos para Android, com criptografia em repouso,
offline e sem backup. Especificação: [`SPEC_Vault_Android.md`](SPEC_Vault_Android.md).
Decisões de arquitetura: [`docs/adr/`](docs/adr/README.md).

**Estado:** M15 concluído (testes integrados, desempenho e release
pessoal 1.0.0; ADR 0020). M14 concluído (configurações, hardening e
privacidade; ADR 0019).
O app cria o Vault no primeiro acesso, desbloqueia por PIN ou digital, abre o
banco cifrado em runtime, bloqueia ao ir para segundo plano (na hora, por
padrão, ou depois de 30 s, 1 min ou 5 min; tela apagada sempre bloqueia), limpa
temporários e órfãos após o primeiro desbloqueio, importa uma ou várias fotos
e vídeos pelo Photo Picker para o armazenamento cifrado, um por vez, oferece
excluir os originais numa única confirmação do sistema depois da validação
(M15, ADR 0020) e lista fotos e vídeos
juntos numa grade paginada por data, com cabeçalho por mês, selo de vídeo e
miniaturas decifradas em memória pelo carregador de imagens do app
(regeneradas a partir da cópia cifrada quando faltam ou estão corrompidas).
Tocar numa foto abre o visualizador em tela cheia (M10, ADR 0015); tocar
num vídeo abre o player, que decifra sob demanda só os segmentos lidos
(M11, ADR 0016). Pastas virtuais organizam a biblioteca: criar, renomear,
excluir (as mídias voltam para "Sem pasta"), abrir a grade de uma pasta e
mover itens por seleção múltipla, pelo visualizador ou pelo player (M12,
ADR 0017). Mídias podem ser excluídas de vez, com confirmação, pela seleção,
pelo visualizador ou pelo player: a linha sai do banco e o conteúdo cifrado
e a miniatura saem do armazenamento privado (M13, ADR 0018). Configurações
trazem tempo de bloqueio, troca de PIN, uso de armazenamento, avisos de
perda permanente e limites, e a tela de licenças (M14, ADR 0019).

## Requisitos

- JDK 17+ (testado com OpenJDK 21).
- Android SDK com `platforms;android-37.2` e `build-tools` 36.x
  (`ANDROID_HOME` ou `local.properties` com `sdk.dir`).
- Aparelho Android 13+ (API 33) com depuração USB autorizada.
  Aparelho de referência: moto g86 5G, Android 17.

O Gradle é baixado pelo wrapper (`./gradlew`); checksum fixado em
`gradle/wrapper/gradle-wrapper.properties`.

## Comandos

| Objetivo | Comando |
|---|---|
| Build debug | `./gradlew assembleDebug` |
| Build release (assinado só com `MYVAULT_KEYSTORE_PASSWORD`; ver [`docs/release.md`](docs/release.md)) | `./gradlew assembleRelease` |
| Verificação completa (lint, testes JVM, privacidade do manifesto) | `./gradlew spotlessCheck check` |
| Formatar código | `./gradlew spotlessApply` |
| Instalar no aparelho | `./gradlew installDebug` |
| Testes instrumentados no aparelho | `./gradlew connectedDebugAndroidTest` |
| Só a verificação de manifesto | `./gradlew verifyDebugManifestPrivacy verifyReleaseManifestPrivacy` |
| Medição de `cipher_memory_security` (opt-in, um modo por processo) | ver abaixo |
| Benchmarks de segmento Tink e PBKDF2 (opt-in) | ver abaixo |
| Medição do buffer do player (opt-in) | ver abaixo |
| Robustez e desempenho do M15 (opt-in) | ver "Testes opt-in do M15" |

Relatórios: `app/build/reports/` (lint, `manifest-privacy/`) e
`app/build/outputs/androidTest-results/`.

Use o `adb` do SDK (`$ANDROID_HOME/platform-tools/adb`); misturar versões do
`adb` derruba o servidor.

No Windows, use `.\gradlew.bat` no PowerShell e o
`%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`. Ambiente do M10:
Microsoft OpenJDK 21.0.13.1, plataforma Android 37.2, Build Tools 36.1.0
(o AGP também instalou seu padrão 36.0.0). `local.properties`, ignorado pelo
Git, usa `sdk.dir=C\:/Users/<user>/AppData/Local/Android/Sdk`. Se a sessão
herdou `JAVA_HOME` antigo, leia `[Environment]::GetEnvironmentVariable('JAVA_HOME','User')`
e ajuste somente o processo.

Os testes JVM comparam caminhos de forma independente do separador do SO
e simulam falhas de leitura por diretório no lugar de objeto (sem depender
de `File.setReadable`, não portável para Windows). O teste existente de
links simbólicos exige o privilégio correspondente no Windows; na validação
do M10, a suíte JVM foi executada em PowerShell elevado, autorizado pelo
usuário. O teste permanece ativo, sem exclusão ou supressão.

Os testes instrumentados do banco usam SQLCipher real com chaves aleatórias
descartáveis, em `noBackupFilesDir/test-db-*` (apagado ao fim de cada teste).
Os de chaves usam o Keystore real com aliases `dev.myvault.test.<uuid>` e
diretórios `noBackupFilesDir/test-keys-*`/`test-exposure-*`, apagados ao fim.
Cada abertura de slot custa ~2,9 s no aparelho (PBKDF2, ADR 0008).

As medições opt-in são puladas na suíte normal. D3 do M2 (ADR 0007):

```sh
./gradlew installDebug installDebugAndroidTest
adb shell am instrument -w \
  -e class dev.myvault.core.database.MemorySecurityBenchmarkTest \
  -e vaultBenchmark off \
  br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner   # repetir com "on"
adb logcat -d -s VaultDbBenchmark:I
```

D3 e D4 do M3 (ADR 0008), tamanho de segmento e iterações PBKDF2. Só
tempos vão para o logcat; argumentos opcionais entre colchetes:

```sh
./gradlew installDebug installDebugAndroidTest
adb shell am instrument -w \
  -e class dev.myvault.core.crypto.SegmentSizeBenchmarkTest \
  -e vaultBenchmark segment \
  [-e vaultBenchmarkMiB 64 -e vaultBenchmarkRounds 3 -e vaultBenchmarkPauseS 30] \
  br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s VaultCryptoBenchmark:I

adb shell am instrument -w \
  -e class dev.myvault.core.security.PinKdfBenchmarkTest \
  -e vaultBenchmark pbkdf2 \
  [-e vaultBenchmarkIterations 600000,800000 -e vaultBenchmarkRounds 3 -e vaultBenchmarkPauseS 20] \
  br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s VaultKdfBenchmark:I
```

D3 do M11 (ADR 0016), buffer do player com vídeo de bitrate alto gerado no
aparelho (só números no logcat):

```sh
./gradlew installDebug installDebugAndroidTest
adb shell am instrument -w \
  -e class dev.myvault.data.video.VideoBufferBenchmarkTest \
  -e vaultBenchmark video \
  [-e vaultBenchmarkWidth 3840 -e vaultBenchmarkHeight 2160 -e vaultBenchmarkMbps 100 \
   -e vaultBenchmarkSeconds 30 -e vaultBenchmarkTargetMiB 32] \
  br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s VaultVideoBenchmark:I
```

## Garantias verificadas no build

- O manifesto mesclado não pode conter `INTERNET` nem permissões amplas de
  armazenamento/mídia, e só pode pedir permissões de uma lista fechada
  (`USE_BIOMETRIC`, `HIDE_OVERLAY_WINDOWS` e a permissão de assinatura do
  androidx.core); o build
  falha se uma dependência adicionar outra. `ACCESS_NETWORK_STATE` e
  `WAKE_LOCK`, declaradas pelo Media3, são removidas no manifesto do app
  (ADR 0016, D2).
- `allowBackup="false"` e `dataExtractionRules` excluindo backup em nuvem e
  transferência entre aparelhos.
- Lint e warnings do Kotlin tratados como erro; formatação ktlint obrigatória.
- `verifyReleaseThirdPartyNotices` (dependência de `check` e `assemble`):
  todo componente do `runtimeClasspath` de release precisa estar em
  `app/src/main/res/raw/third_party_components.txt` (relatório em
  `app/build/reports/third-party/release.txt`). Ao adicionar uma
  dependência, acrescentar a linha `grupo:nome — licença`.
- Release: só `arm64-v8a`; R8 remove as chamadas de `android.util.Log`,
  inclusive as de bibliotecas (conferir com
  `dexdump -d classes.dex | grep -c 'Landroid/util/Log;'` → 0); sem bloco de
  metadados de dependências no APK (ADR 0019, D5).
- Checklist de privacidade com evidências: [`docs/privacy-checklist.md`](docs/privacy-checklist.md).

## Banco de dados

Room 3 + SQLCipher (banco inteiro cifrado, chave bruta de 256 bits recebida
pela fábrica `VaultDatabaseFactory`). Esquema exportado em `app/schemas/`
(versão atual: 3; v2 trouxe `media_items.contentSha256`, v3 a tabela
`app_settings`); qualquer mudança exige migração testada (`VaultMigrations`).
Modelo e decisões: ADRs 0007, 0011 e 0019.

## Criptografia e chaves

Detalhes e medições: ADR 0008.

- Objetos (`core/crypto`): `"MVLT" | formatVersion | keyId | ciphertext Tink`
  (AES-256-GCM-HKDF Streaming, segmentos de 64 KiB). A associated data
  vincula versão, tipo (`content`/`thumbnail`) e nome físico. Leitura por
  stream, channel e channel seekable; erros tipados (`VaultCryptoException`).
- Chaves (`core/security`): `K_pin` HMAC-SHA256 no Keystore (TEE). O slot
  `noBackupFilesDir/vault/keys/pin.slot` protege o keyset Tink e a chave de
  256 bits do banco, com PBKDF2-HMAC-SHA256 de 600 000 iterações. Cada
  tentativa de PIN exige o Keystore do aparelho. `VaultKeyManager` cria,
  abre, troca o PIN e rotaciona a chave de conteúdo.
- O vetor dourado do formato v1 (`app/src/test/resources/crypto/`) usa um
  keyset só de teste; ele garante que versões futuras continuem lendo o v1.

## Armazenamento de objetos

Detalhes: ADR 0010.

- `noBackupFilesDir/vault/objects/` (conteúdo), `thumbs/` (miniaturas) e
  `tmp/` (escritas em andamento); nomes de 32 caracteres hex aleatórios, sem
  extensão.
- Escrita (`VaultObjectStore`): checagem de espaço (estimativa + reserva de
  64 MiB, `StorageManager.allocateBytes` quando só cabe limpando cache
  alheio) → temporário com SHA-256 do texto claro → `fsync` → releitura e
  decifragem completa → `ATOMIC_MOVE` → `fsync` do diretório. Falha ou
  cancelamento apaga o temporário.
- Erros: `StorageFull`, `ObjectMissing`, `ValidationFailed`, `Io`, sem
  caminho na mensagem; corrupção na leitura como `VaultCryptoException`.
- Manutenção uma vez por processo após o primeiro desbloqueio, cancelada no
  bloqueio, e de novo no desbloqueio seguinte a uma exclusão que deixou
  arquivos para trás (ADR 0018): apaga `tmp/` fora de escritas ativas, nomes inválidos e objetos
  sem registro, e marca `ERROR` registros sem objeto. Erro de banco aborta
  sem apagar nada. Com `media_items` vazio, objetos sem registro são mantidos
  (proteção contra banco recriado).

Os testes instrumentados de armazenamento usam `noBackupFilesDir/test-storage-*`
(apagado ao fim), exceto o de privacidade, que usa o Vault real do app de
teste como a `VaultTestRule`.

## Importação

Detalhes: ADR 0011 (uma mídia) e ADR 0020 (lote).

- FAB "Importar" na galeria → Photo Picker (`PickMultipleVisualMedia`, fotos
  e vídeos até o limite do sistema, sem permissão de armazenamento).
- Lote (ADR 0020, D1): os itens passam um por vez pelo fluxo abaixo, cada um
  com sua `ImportOperation` criada na vez dele. Diálogo com "Mídia N de M",
  progresso do arquivo e total; tela acesa (`keepScreenOn`) só enquanto roda.
  "Cancelar" mantém os já importados e limpa o parcial (se o item atual já
  está sendo registrado, o lote para depois dele). Bloquear cancela o lote.
  Resumo por item, identificado pela posição (nunca pelo nome). O lote vive
  só em memória; nenhuma migração.
- `MediaImporter` (escopo de aplicação): `SELECTED → COPYING → ENCRYPTING →
  VERIFYING → READY_TO_DELETE_ORIGINAL → ORIGINAL_REMAINS`. Metadados só de
  colunas não identificadoras (tamanho, MIME, data, duração, dimensões); MIME
  real pelos bytes iniciais; cifra e validação pelo `VaultObjectStore`;
  deduplicação por SHA-256; miniatura WebP 512 px gerada da origem em memória
  e cifrada em `thumbs/` (falha não derruba a importação).
- Progresso, cancelar e diálogo de resultado com prévia carregada pelo
  `VaultImageLoader` (ADR 0013).
  Cada bloqueio cancela a importação; operações pendentes são reconciliadas a
  cada desbloqueio.
- Os testes JVM rodam com heap de 256 MiB (`app/build.gradle.kts`), para que a
  importação de 512 MiB prove o streaming. Os instrumentados de importação
  geram as fontes (JPEG, MP4 com `MediaCodec`) em
  `noBackupFilesDir/test-import-*` (apagado ao fim) e usam o Vault real do app
  de teste.

## Miniaturas e carregamento de imagens

Detalhes: ADR 0013.

- Coil 3.7.0, só `coil-core` e `coil-compose-core`, com um `ImageLoader`
  próprio (`VaultImageLoader`) passado às telas. Sem cache em disco, sem
  rede, sem componentes por `ServiceLoader`, sem logger.
- Cache de memória: 15% da classe de memória, no máximo 48 MiB; limpo a cada
  bloqueio e em `onTrimMemory`. Pedidos com o Vault bloqueado são recusados e
  resultados de uma sessão anterior, descartados.
- O carregador decifra `thumbs/<nome>` num array do tamanho exato (até
  4 MiB), decodifica com `ImageDecoder` no tamanho pedido (até 512 px) e zera
  o array; o Coil só recebe o bitmap.
- Miniatura ausente, corrompida, não decodificável ou nula: regenerada sob
  demanda a partir do conteúdo cifrado (imagem por `openProxyFileDescriptor`,
  vídeo por `MediaDataSource`), uma por vez; falhas ficam lembradas até o fim
  do processo. Troca no banco só se o nome ainda for o antigo; o arquivo
  antigo é apagado depois.
- Peça de UI: `VaultThumbnail` (prévia do resultado da importação e células
  da galeria). `ThumbnailGridScrollTest` rola uma grade só de teste com 200
  miniaturas cifradas.

## Galeria e paginação

Detalhes e medições: ADR 0014.

- Paging 3.5.3, só `paging-common` e `paging-compose` (`paging-testing` só
  nos testes); sem `paging-runtime` e sem `room3-paging`.
- `MediaPagingSource` por keyset `(sortDate, id)`: append depois do último
  item, prepend pela ordem oposta invertida, refresh centrado no item mais
  perto da âncora. As consultas usam row value
  (`(sortDate, id) < (?, ?)`), busca por faixa no índice conferida com
  `EXPLAIN QUERY PLAN` no aparelho.
- Páginas de 40, carga inicial de 40, prefetch de 40, sem placeholders, no
  máximo 400 itens em memória.
- Invalidação pelo `InvalidationTracker` do Room em `media_items`:
  importação, movimentação, exclusão e reparo de miniatura refazem a lista.
- Um `Pager` novo a cada bloqueio, desbloqueio e troca de ordem; bloqueado,
  a fonte devolve erro sem abrir nada. A UI recebe só id, tipo, referência da
  miniatura, data, duração e se o item está quebrado (sem nome físico).
- Ordem mais recente/mais antiga na barra superior, gravada no banco cifrado
  (`app_settings`) e restaurada ao desbloquear (M14). Cabeçalho por mês, selo de play com duração,
  descrição acessível com tipo e data completa; itens com status `ERROR`
  mostram o ícone de erro.
- `GalleryPagingDatabaseTest` usa bancos descartáveis com 10 000 linhas só de
  metadados (`noBackupFilesDir/test-db-*`); `GalleryGridTest` e
  `GalleryImportFlowTest` usam o Vault real do app de teste (`VaultTestRule`),
  o primeiro com um `ImageLoader` de teste.

## Visualizador de imagens

Detalhes e resultados: ADR 0015.

- Foto da grade → rota somente em memória, sem barra/rail de navegação.
  A ordem da galeria é capturada no toque; anterior/próxima consultam uma
  foto por keyset `(sortDate, id)`, filtrando `IMAGE` no banco e pulando vídeos.
- `ImageDecoder` sobre a fonte proxy reutilizada do M8 (`ChannelImageSource`),
  em IO, com EXIF aplicado pela plataforma. Sem arquivo decifrado nem array
  com o arquivo comprimido inteiro. GIF/WebP animados são apresentados como
  imagem estática; os formatos disponíveis dependem do Android no aparelho.
- Bitmap de software ARGB_8888/sRGB limitado a `min(10% da classe de memória,
  32 MiB)`, lado máximo de 4096 px e alocação real conferida. **Fotos maiores
  são reduzidas: o zoom amplia esse bitmap e não recupera todo o detalhe
  original.** O orçamento não inclui toda a memória transitória do decoder/GPU.
- Pinça entre 1× e 5× e pan limitado à foto encaixada. No encaixe inicial,
  swipe horizontal troca de foto; com zoom ou multitoque, faz pan/zoom.
  Botões anterior/próxima/fechar/bloquear e ações acessíveis de ampliar e
  restaurar encaixe. Troca de foto e mudança do tamanho da janela restauram
  o encaixe; a foto e a sessão sobrevivem à rotação.
- Apenas a foto atual, sem cache completo nem prefetch. A tela retira a
  imagem anterior antes do próximo decode; um mutex serializa decodificações.
  Sair ou bloquear cancela pedidos, fecha canais e descarta resultados de
  outra geração. Bitmaps ainda não publicados podem ser reciclados; os que
  chegaram à renderização são liberados por remoção das referências/GC.
- Carregamento e erro genérico com nova tentativa, sem detalhes privados.
  Um item indisponível não impede fechar ou navegar para seus vizinhos.
  Nada privado em `Bundle`, `SavedStateHandle` ou `rememberSaveable`; a chave
  da entrada Navigation 3 é fixa, sem ID da foto.

## Player de vídeo

Detalhes e medições: ADR 0016.

- Vídeo da grade → rota `Player` somente em memória, um vídeo, sem
  anterior/próxima e sem barra/rail. Chave fixa no Navigation 3; nenhum ID
  em `Bundle` ou estado salvável; o bloqueio descarta a rota.
- Media3 1.11.2: `media3-exoplayer` e `media3-ui-compose` (superfície e
  state holders), com controles próprios em Material 3: reproduzir/pausar,
  seek com posição/duração, silenciar e tela cheia. O player abre em tela
  cheia; durante a reprodução os controles somem 2 s após o último toque.
  Toque perto do centro pausa e mostra controles e barras do sistema;
  fora do centro, mostra ou esconde os controles; reproduzir volta à tela
  cheia. Teclas de volume no canal de mídia enquanto o player está na
  tela; tela acesa por `keepScreenOn` só durante a reprodução, sem wake
  lock.
- `VaultDataSource` próprio: cada abertura usa um canal seekable novo do
  `VaultObjectStore` (posição e tamanho do texto claro); o Tink decifra e
  autentica só os segmentos de 64 KiB lidos. URI opaca `vault://video`,
  fábrica presa a um item e a uma geração da sessão; cada leitura confere
  o desbloqueio. Sem `CacheDataSource`/`SimpleCache` e sem arquivo
  decifrado.
- Buffer explícito: alvo rígido de 32 MiB, 5–30 s, início/retomada com 1 s.
  Medido no aparelho até ~117 Mbps (4K) sem travadas.
- Erros de criptografia, objeto ausente, armazenamento e sessão fechada não
  são tentados de novo. Mensagens genéricas: "formato não suportado neste
  aparelho" (decoder/contêiner ou nenhuma faixa de vídeo suportada) e "não
  foi possível ler o vídeo" (com nova tentativa).
- Foco de áudio (`USAGE_MEDIA`/`CONTENT_TYPE_MOVIE`), pausa ao desconectar
  o fone, sem `MediaSession`, notificação ou segundo plano. Log do Media3
  desligado. O player vive no ViewModel da entrada: sobrevive à rotação e é
  liberado ao fechar, voltar e bloquear.
- Os testes instrumentados geram H.264 com `MediaCodec`
  (`noBackupFilesDir/test-video-*`, `test-player-flow-*`, apagados ao fim)
  e cifram no Vault real do app de teste.

## Pastas

Detalhes e resultados: ADR 0017.

- Pastas são virtuais: mover é um `UPDATE` de `folderId` numa transação
  (lotes de 500 IDs); nenhum objeto cifrado é copiado ou reescrito. Esquema
  v2 sem migração.
- Aba Pastas: "Sem pasta" fixa e depois as pastas por nome, com contagem,
  paginadas por keyset em `nameKey` com `COUNT` correlacionado pelo índice
  `(folderId, sortDate, id)`, invalidadas pelo tracker em `folders` e
  `media_items`. FAB "Nova pasta"; renomear/excluir no menu da linha.
- Pasta aberta (`FolderContent`): a grade da galeria com escopo próprio,
  ordem global, título "nome (N)", renomear/excluir na barra. Excluir pede
  confirmação com a contagem; numa transação, as mídias voltam para "Sem
  pasta" e a pasta é apagada; a rota fecha.
- Seleção múltipla (toque longo, toque alterna, voltar sai) em "Todas as
  mídias", na pasta e em "Sem pasta"; "Mover" abre a folha de destino ("Sem
  pasta", pastas, "Nova pasta…"). Visualizador e player têm "Mover para
  pasta" e continuam no item. O visualizador aberto de uma pasta ou de "Sem
  pasta" navega só nesse escopo.
- Seleção, folha, diálogos e texto digitado ficam só em memória (nunca em
  `Bundle`/`rememberSaveable`); o bloqueio descarta tudo. Diálogos, folha e
  menu usam `SecureFlagPolicy.SecureOn`. O campo de nome pede
  `IME_FLAG_NO_PERSONALIZED_LEARNING` e desliga a correção automática;
  **o teclado pode ignorar esses pedidos**.
- Nenhum nome de pasta ou ID em log; erros com mensagens genéricas.

## Exclusão de itens do Vault

Detalhes e resultados: ADR 0018.

- Permanente, sem lixeira. "Excluir" na barra de seleção de "Todas as
  mídias", da pasta e de "Sem pasta", no visualizador (mostra a próxima foto
  do escopo, senão a anterior, senão fecha) e no player (pausa, libera o
  player e volta). Itens com erro também podem ser excluídos.
- Confirmação em janela com `SecureOn`: "Excluir esta mídia?" ou "Excluir N
  mídias?", com o aviso de que não dá para desfazer e de que o armazenamento
  flash não garante o apagamento físico.
- Uma transação apaga as linhas (lotes de 500 IDs) e devolve os nomes
  físicos; depois, conteúdo e miniatura são apagados com
  `VaultObjectStore.delete`, sem sobrescrita, mesmo que o app bloqueie no
  meio. Nunca fica linha apontando para objeto ausente.
  `import_operations.mediaItemId` vira `NULL` pela FK. Sem migração.
- Resultado na snackbar: "N mídias excluídas."; se algum arquivo não puder
  ser apagado, "…; alguns arquivos serão removidos depois." e a manutenção de
  órfãos roda de novo no próximo desbloqueio; falha no banco, "Não foi
  possível excluir. Nada foi alterado.". As miniaturas dos itens excluídos
  saem do cache de memória.
- Recusada enquanto uma importação roda ou o resultado dela está aberto
  (protege a oferta de excluir o original de uma duplicata); a exclusão em
  andamento faz uma nova importação devolver `BUSY`.
- O bloqueio descarta a confirmação e a seleção.
- **Limite:** um crash entre o commit e o apagamento, com a tabela vazia
  depois, deixa o resíduo cifrado até existir um registro (salvaguarda do
  ADR 0010, D4).
- `MediaDeletionIntegrationTest` usa SQLCipher real e
  `noBackupFilesDir/test-storage-*` (apagado ao fim); `DeleteFlowTest` usa
  o Vault real do app de teste.

## Exclusão do original

Detalhes: ADR 0012 e ADR 0020 (lote).

- Lote (ADR 0020, D2): no fim, "Excluir originais" pede **uma única**
  `createDeleteRequest` com todos os excluíveis; cada origem é aberta antes
  do pedido (as que sumiram ficam fora, `SOURCE_GONE`) e conferida uma a uma
  depois. O resumo mostra o motivo de cada original que ficou.
- Oferecida no diálogo de resultado ("Excluir original" / "Manter original")
  só quando a origem vira um item do MediaStore: URI do MediaStore, URI do
  provedor local do Photo Picker do próprio usuário ou documento SAF de
  mídia/armazenamento (`MediaStore.getMediaUri`). Picker de nuvem e outros
  provedores: não excluível (`DELETE_UNSUPPORTED`). Nenhuma permissão nova.
- Duplicata: só depois de reler e decifrar inteira a cópia existente.
- A origem é aberta antes de oferecer e no toque; a operação vai para
  `ORIGINAL_DELETE_REQUESTED` antes do `MediaStore.createDeleteRequest`
  (permanente). Depois de qualquer resposta, a origem é aberta de novo:
  `FileNotFoundException` → `COMPLETED`; ainda abre → `ORIGINAL_REMAINS` com
  `DELETE_DECLINED`/`DELETE_FAILED`; outra falha → `DELETE_UNVERIFIED`.
- O diálogo do sistema só pausa a activity: o Vault não bloqueia durante a
  confirmação. Um bloqueio descarta a oferta e respostas atrasadas; o
  reconciliador fecha a linha no desbloqueio seguinte.
- As mensagens não alegam exclusão de nuvem, lixeiras, backups ou
  mensageiros, nem apagamento físico.
- `OriginalDeletionFlowTest` grava imagens próprias em
  `Pictures/MyVaultTest/` pelo MediaStore, responde ao diálogo real do sistema
  por UiAutomation e apaga o que sobrar ao fim.

## Acesso (PIN, biometria e bloqueio)

Detalhes: ADR 0009.

- Primeiro acesso: aviso de que não há recuperação → PIN de 6 dígitos →
  confirmação → criação (~3 s) → oferta de digital.
- Desbloqueio por PIN (~2,9 s de PBKDF2) ou digital (`K_bio` no Keystore,
  `BIOMETRIC_STRONG` por uso, slot `keys/bio.slot`). A digital é desativada
  sozinha quando as biometrias do aparelho mudam.
- Tentativas em `keys/attempts.state`: atraso de 30 s a partir do 5º erro,
  dobrando até 1 h.
- Bloqueio quando a activity sai de cena (`onStop`), exceto em rotação:
  na hora ("Imediatamente", padrão) ou depois de 30 s, 1 min ou 5 min. Tela
  apagada sempre bloqueia; o prazo é conferido em `onStart`, antes do
  primeiro frame, com `elapsedRealtime` e `BOOT_COUNT` (ADR 0019, D1).
  `FLAG_SECURE`, sem miniatura em recentes e overlays de outros apps ocultos
  em todas as telas.
- Troca de PIN em Configurações: PIN atual (mesmas tentativas e atrasos) →
  novo → confirmação → ~6 s de regravação do slot; a digital continua
  valendo. Um bloqueio no meio não interrompe a troca; a tela de bloqueio
  avisa qual PIN vale (ADR 0019, D3).
- Sessão com escopo de aplicação (`AppContainer`, DI manual): chaves e banco
  aberto só existem enquanto desbloqueado.
- Slot corrompido, `K_pin` ausente ou banco sem slot: tela bloqueante, sem
  ação de apagar.
- Banco ilegível com o PIN certo (SQLite "not a database"/"malformed"; ADR
  0020, D5): a mesma tela bloqueante, com mensagem própria ("O banco do Vault
  está danificado"); nada é apagado. Erros transitórios continuam como falha
  na tela de bloqueio.

Os testes instrumentados que abrem `MainActivity` usam o Vault real do app
de teste (`noBackupFilesDir/vault` e os aliases de produção do Keystore),
recriado e apagado a cada teste (`VaultTestRule`). Não rode a suíte num
aparelho com um Vault que você queira manter na versão debug.

## Configurações

Detalhes: ADR 0019.

- Segurança: bloquear agora, bloqueio automático, alterar PIN, digital.
- Armazenamento: número de fotos e vídeos, espaço usado pelo Vault (objetos,
  miniaturas, chaves e banco) e espaço livre no aparelho; calculado em IO, sem
  caminhos na tela.
- Sobre: versão, aviso de perda permanente, limites de segurança e
  "Licenças" (textos de `res/raw`).
- Preferências (tempo de bloqueio, ordem da galeria) ficam na tabela
  `app_settings` do banco cifrado (esquema v3); com o Vault bloqueado, valem
  os padrões até o próximo desbloqueio.

## Release pessoal

`br.com.heavygo.maivault`, versão 1.0.0 (`versionCode` 2), assinado com a
chave pessoal PKCS#12 em `signing/` (pasta ignorada pelo git, junto com o
script `signing/release.sh`). Build, assinatura, guarda da
chave, verificações (`apksigner`, `aapt2`, `dexdump`) e instalação:
[`docs/release.md`](docs/release.md). O debug é `br.com.heavygo.maivault.debug`
("Vault (debug)") e convive com o release; a suíte instrumentada apaga só o
Vault do debug.

## Testes de tela apagada

`ScreenOffLockTest` usa o `KEYCODE_SLEEP` real e só roda com
`-e vaultScreenOff on`. Com tela de bloqueio segura, o aparelho fica
bloqueado depois de cada método; desbloqueie-o antes do próximo:

```bash
adb shell am instrument -w \
  -e class dev.myvault.ScreenOffLockTest#sleepKeyInTheForegroundLocks \
  -e vaultScreenOff on br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w \
  -e class dev.myvault.ScreenOffLockTest#sleepKeyInTheBackgroundLocksDuringTheGracePeriod \
  -e vaultScreenOff on br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner
```

## Testes opt-in do M15

Pulados na suíte normal (ADR 0020). Instalar antes com
`./gradlew installDebug installDebugAndroidTest`; `R` abaixo é
`br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner`.
Só contagens, tamanhos e tempos vão para o logcat.

```sh
ADB="$ANDROID_HOME/platform-tools/adb -s ZF525JVG7R"
R=br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner

# Processo encerrado durante a importação, em duas fases (checkpoint: encrypting, offer ou deleting).
$ADB shell am instrument -w -e class dev.myvault.robustness.ProcessDeathImportTest \
  -e vaultKill phase1 -e vaultKillAt encrypting $R &
until $ADB logcat -d -s VaultKillTest:I | grep -q READY; do sleep 1; done
$ADB shell am force-stop br.com.heavygo.maivault.debug; wait
$ADB logcat -c
$ADB shell am instrument -w -e class dev.myvault.robustness.ProcessDeathImportTest -e vaultKill phase2 $R

# Armazenamento cheio real: enche a partição com arquivos preenchidos (posix_fallocate) e apaga no fim.
$ADB shell am instrument -w -e class dev.myvault.robustness.DiskFullImportTest -e vaultDiskFull on $R
# Se a execução for abortada no meio, apagar o preenchimento à mão (a próxima execução também apaga):
$ADB shell "run-as br.com.heavygo.maivault.debug rm -rf /data/data/br.com.heavygo.maivault.debug/no_backup/test-filler"

# Arquivo acima de 2 GiB e vídeo longo gerado no aparelho ([-e vaultLargeMinutes 20]).
$ADB shell am instrument -w -e class dev.myvault.robustness.LargeMediaImportTest -e vaultLarge on $R

# Biblioteca de 5 000 itens reais e tempo do desbloqueio às primeiras miniaturas
# ([-e vaultPerfKeep on] mantém a biblioteca para a próxima rodada e para o script abaixo).
$ADB shell am instrument -w -e class dev.myvault.performance.GalleryPerformanceTest -e vaultPerf on -e vaultPerfKeep on $R
$ADB logcat -d -s VaultGalleryPerf:I
# Flings (dumpsys gfxinfo) e PSS em 5 ciclos no app iniciado normalmente; medir num build não
# depurável com R8 (procedimento no cabeçalho do script e no ADR 0020).
bash docs/gallery-perf.sh

# Upgrade com dados a partir do M13 (esquema v2): ver o procedimento no ADR 0020.
$ADB shell am instrument -w -e class dev.myvault.robustness.UpgradeFromM13Test -e vaultUpgrade verify $R
```

`DatabaseCorruptionTest` (banco danificado, D5) roda na suíte normal.

## Estrutura

Módulo único `app`, pacote `dev.myvault`, subpacotes por responsabilidade
(`core/*`, `data/*`, `domain/*`, `feature/*`), conforme a seção 3.3 da spec,
mais `app/` (raiz da UI, portão de bloqueio e navegação) e
`core/designsystem/` (tema e componentes). Rotas e componentes:
[`docs/navigation.md`](docs/navigation.md).

## Licenças de terceiros

A lista completa do que o release embarca (132 componentes) está em
`app/src/main/res/raw/third_party_components.txt` e na tela "Licenças",
com os textos da Apache 2.0 e da licença do SQLCipher; a tarefa
`verifyReleaseThirdPartyNotices` mantém a lista em dia.

- [SQLCipher](https://www.zetetic.net/sqlcipher/) Community Edition
  (Zetetic LLC), licença "BSD-style": exige atribuição e reprodução do aviso de
  licença nos materiais do app (<https://www.zetetic.net/sqlcipher/license/>).
  Exibida na tela "Licenças" (M14).
- [AndroidX Biometric](https://developer.android.com/jetpack/androidx/releases/biometric)
  1.4.0 (`biometric`, `biometric-compose`): Apache 2.0.
- [Tink](https://github.com/tink-crypto/tink-java) (`tink-android`) e suas
  dependências `gson`, `jsr305` e `error_prone_annotations`: Apache 2.0
  (declarado nos POMs). Avisos exibidos na tela "Licenças" (M14).
- [Coil](https://github.com/coil-kt/coil) 3.7.0 (`coil-core`,
  `coil-compose-core`) e as dependências novas que ele traz: okio 3.18.2,
  AndroidX ExifInterface 1.4.2 e `org.jetbrains.compose.foundation` 1.13.0:
  Apache 2.0 (declarado nos POMs). Avisos exibidos na tela "Licenças" (M14).
- [AndroidX Paging](https://developer.android.com/jetpack/androidx/releases/paging)
  3.5.3 (`paging-common`, `paging-compose`): Apache 2.0.
- [AndroidX Media3](https://developer.android.com/jetpack/androidx/releases/media3)
  1.11.2 (`media3-exoplayer`, `media3-ui-compose` e as dependências
  `media3-common`, `-common-ktx`, `-container`, `-database`, `-datasource`,
  `-decoder`, `-extractor`): Apache 2.0. Avisos exibidos na tela "Licenças"
  (M14).
- [Guava](https://github.com/google/guava) 33.3.1-android, `failureaccess`
  1.0.2 e `listenablefuture` 9999.0 (trazidos pelo Media3): Apache 2.0
  (declarado nos POMs). Avisos exibidos na tela "Licenças" (M14).
- Ícones: [Material Symbols](https://github.com/google/material-design-icons)
  (Apache 2.0), copiados como vector drawables em `res/drawable/ic_*.xml`;
  os do M12 (`ic_arrow_back`, `ic_check_circle_filled`, `ic_inbox`,
  `ic_more_vert`, `ic_radio_unchecked`) são Material Icons (Apache 2.0) do
  conjunto Vector Asset do Android Studio.

## Limites

Sem backup: desinstalar o app, limpar seus dados, resetar o aparelho ou perder
as chaves do Keystore torna o conteúdo irrecuperável.
