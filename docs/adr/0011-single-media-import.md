# ADR 0011 — Importação de uma mídia (vertical slice)

**Status:** Aceita (M6, 2026-12-17). D1–D8 foram aprovadas antes da
implementação, todas na opção recomendada. As "Escolhas de implementação"
derivam delas e não mudam nenhuma decisão aprovada.

> **Atualização do M15 (ADR 0020, D1):** a importação aceita várias mídias
> pelo `PickMultipleVisualMedia`, processadas uma por vez por este mesmo
> fluxo; a de uma mídia é um lote de um item. `ImportState.Finished` carrega
> a lista de resultados e o reconciliador recebe o conjunto de operações
> ativas.

> **Atualização do M7 (ADR 0012):** depois da transação a operação não vai
> mais direto para `ORIGINAL_REMAINS`. Ela fica em `READY_TO_DELETE_ORIGINAL`
> enquanto a exclusão do original é oferecida, ou termina em
> `ORIGINAL_REMAINS` com o motivo (`DELETE_UNSUPPORTED`, `SOURCE_GONE`,
> `VALIDATION_FAILED` para a duplicata cuja cópia não passa na releitura). O
> reconciliador trata `ORIGINAL_DELETE_REQUESTED`, e as mensagens de
> resultado deixaram de dizer que o original nunca é excluído. D1–D8 não
> mudaram.

> **Atualização do M8 (ADR 0013):** a prévia do resultado (D8) não é mais
> decifrada e decodificada no `ImportViewModel`. `ImportResult.Imported` e
> `AlreadyInVault` levam o `itemId`, o estado da tela expõe um
> `ThumbnailRef` e o diálogo usa a peça `VaultThumbnail` com o carregador de
> imagens do app; `MediaImportGateway.readThumbnail` foi removido. Miniatura
> ausente, corrompida ou nula é regenerada a partir da cópia cifrada.
> `ThumbnailBitmaps` passou a concentrar a decodificação, o quadro de vídeo e
> o WebP usados na importação e na regeneração. D1–D8 não mudaram.

## Contexto

O M6 liga as peças dos milestones anteriores: Photo Picker → leitura em fluxo
→ `VaultObjectStore` (ADR 0010) → registro no banco SQLCipher (ADR 0007),
sem excluir o original (M7). Faltavam: o fluxo de estados da operação, o
comportamento no bloqueio, a miniatura, a deduplicação, a identificação do
MIME real e a migração que guarda o SHA-256.

Fato verificado no aparelho (moto g86 5G, Android 17) antes das decisões: o
Photo Picker (`com.google.android.photopicker`) é translúcido; com ele aberto
a `MainActivity` fica em `PAUSED`, não `STOPPED`, então o bloqueio em
`onStop` (ADR 0009, D2) não dispara durante a seleção.

## Fluxo

```
FAB → selectionToken() (geração da sessão) → PickVisualMedia(ImageAndVideo)
start(uri, token)                            ── D3: token ≠ geração atual → descarta
SELECTED   operação criada (sourceUri)       ── sob o mutex da reconciliação
COPYING    metadados não identificadores; abre a URI; lê 64 bytes; MIME real (D7)
           └ não suportado → FAILED/UNSUPPORTED_TYPE antes de criar arquivo
ENCRYPTING VaultObjectStore.write: espaço → tmp/ → cifra+SHA-256 → fsync
           → decifra e confere → rename para objects/
VERIFYING  dedupe por SHA-256 (D5) → miniatura (D1) → thumbs/
transação  MediaItem (nomes reservados, SHA-256) + operação → READY_TO_DELETE_ORIGINAL
           ORIGINAL_REMAINS (sourceUri anulada)
```

A UI mostra três fases (copiando, criptografando, verificando) com
porcentagem quando o tamanho é conhecido. "Verificando" cobre a releitura do
store, a miniatura e o registro. O cancelamento fica disponível até o
registro começar.

## D1 — Miniatura

- Gerada da **origem**, numa segunda leitura, inteiramente em memória.
  Imagens: `ImageDecoder` com `setTargetSize` para no máximo 512 px no lado
  maior, alocador de software, orientação EXIF e HEIF tratados pela
  plataforma. Vídeos: `MediaMetadataRetriever.getScaledFrameAtTime(-1,
  OPTION_CLOSEST_SYNC, 512, 512)` sobre `openAssetFileDescriptor`.
- O bitmap vira WebP com perdas (qualidade 80) num `ByteArray` e é reciclado;
  o array é cifrado em `thumbs/` pelo store e zerado. Nenhum arquivo
  intermediário.
- Falha (decodificador, OOM, WebP vazio ou maior que 4 MiB, erro ao gravar)
  não derruba a importação: `thumbnailName = null`. Regenerar a partir da
  cópia cifrada é do M8 (feito sob demanda, ADR 0013, D6).

## D2 — Bloqueio durante a importação

- Cada bloqueio cancela a importação. O temporário é apagado pelo store;
  objetos já renomeados e ainda sem linha são apagados pelo importador; as
  chaves não sobrevivem ao bloqueio (o importador não as guarda além do job).
- O banco fecha no bloqueio, então a linha fica no estado em que parou e é
  reconciliada no desbloqueio (D4). Depois de desbloquear, a galeria mostra
  "Importação interrompida".
- **Limite:** o cancelamento é cooperativo. Uma leitura bloqueada no
  provedor só devolve o controle quando retorna; até lá o job mantém a
  referência ao `VaultObjectCipher` capturado no início (o keyset em memória
  só é liberado quando o job termina). Nenhum byte é escrito depois do
  cancelamento: o `PlaintextSink` verifica o job antes de cada escrita.

## D3 — Resultado do picker com o app bloqueado

A geração da sessão (`VaultSession.currentGeneration()`) é capturada quando o
picker abre. Se o resultado chega com o app bloqueado ou depois de um
bloqueio (geração diferente), a seleção é descartada (`StartResult.DISCARDED`),
sem criar operação. Na prática a recriação da galeria no desbloqueio já
descarta o callback; o token cobre o caso em que ele chegue.

## D4 — Estados e reconciliação

- Fluxo: `SELECTED → COPYING → ENCRYPTING → VERIFYING →
  READY_TO_DELETE_ORIGINAL` (na mesma transação do `MediaItem`) `→
  ORIGINAL_REMAINS` sem código de erro. Nenhuma transição nova na máquina de
  estados do ADR 0007.
- `ImportReconciler`, **a cada desbloqueio** (`UnlockMaintenance` com
  `everyUnlock = true`), ignorando a operação ativa da sessão atual:
  - `SELECTED`/`COPYING`/`ENCRYPTING`/`VERIFYING` → `FAILED` com
    `INTERRUPTED` (os arquivos são temporários ou objetos sem linha, que a
    manutenção de órfãos remove);
  - `READY_TO_DELETE_ORIGINAL` → `ORIGINAL_REMAINS`;
  - `ORIGINAL_DELETE_REQUESTED`: conferência da origem, desde o M7
    (ADR 0012, D5);
  - `clearTerminalSourceUris()` no fim.
- Criação de operação e reconciliação usam o mesmo `Mutex`, e a operação
  ativa é registrada com a geração em que nasceu: depois de um bloqueio ela
  deixa de ser "ativa" e a reconciliação seguinte a fecha.

## D5 — Deduplicação por SHA-256

- Antes da miniatura, o importador procura o SHA-256 do texto claro
  (devolvido pelo store já validado). Se existir, pula a miniatura.
- A transação repete a busca: se o item existe, a operação é vinculada a ele
  (`READY_TO_DELETE_ORIGINAL` → `ORIGINAL_REMAINS`) e os objetos novos são
  apagados; o resultado é "Já estava no Vault". O índice único garante a
  regra mesmo se a checagem prévia não enxergar o item.

## D6 — Migração v1 → v2

- `media_items.contentSha256 BLOB NULL` com índice único
  `index_media_items_contentSha256` (SQLite aceita vários `NULL` num índice
  único; linhas do v1 ficam sem hash).
- `Migration` manual (`VaultMigrations.MIGRATION_1_2`), registrada na
  `VaultDatabaseFactory`; esquema exportado em
  `app/schemas/dev.myvault.core.database.VaultDatabase/2.json`.
- Testada com `MigrationTestHelper` sob SQLCipher: linhas, pastas e operações
  preservadas, índice único efetivo, e abertura de um banco v1 pela fábrica de
  produção.

## D7 — MIME real

- `MimeSniffer` lê até 64 bytes: JPEG, PNG, GIF, WebP, ISO BMFF (`ftyp`:
  HEIC/HEIF/AVIF, MP4, MOV, 3GP/3G2) e EBML (WebM/Matroska). Na caixa `ftyp`,
  a marca principal decide quando é específica; senão a primeira marca
  compatível conhecida; `mif1`/`msf1` sozinhas viram `image/heif`.
- O tipo detectado vence o do provedor. Não reconhecido: aceita o do provedor
  se for `image/*` ou `video/*` (por exemplo `image/x-adobe-dng`,
  `video/mp2t`); senão `UNSUPPORTED_TYPE` antes de criar qualquer arquivo.
  Fonte vazia também é `UNSUPPORTED_TYPE`.
- O tipo define `mediaKind`; `durationMs` só é gravado para vídeo.

## D8 — Resultado

Diálogo com título e mensagem por resultado (importada, já estava no Vault,
cancelada, interrompida, falha por motivo) e, quando há miniatura, uma prévia
decifrada em memória de `thumbs/` (no máximo 4 MiB lidos; o array é zerado
depois de decodificado). No M6 as mensagens diziam que o original não foi
excluído (spec RF-03); desde o M7 o diálogo mostra a oferta e o desfecho da
exclusão (ADR 0012, D2 e D7). A galeria continua vazia até o M9.

## Escolhas de implementação

- **Importador com escopo de aplicação** (`MediaImporter`, no
  `AppContainer`): o estado (`ImportState`) sobrevive à destruição da árvore
  de navegação no bloqueio; a tela só guarda o token da seleção e o bitmap da
  prévia (`ImportViewModel`). Uma importação por vez (`BUSY`).
- **Metadados da URI:** projeção fixa com `SIZE`, `MIME_TYPE`, `DATE_TAKEN`,
  `DURATION`, `WIDTH`, `HEIGHT` (os nomes de `PickerMediaColumns`, declarados
  por `MediaColumns` porque as constantes do picker exigem nível de extensão
  do SDK). Se o provedor recusar, só `OpenableColumns.SIZE`; o MIME cai em
  `ContentResolver.getType`. Nunca nome, caminho, dono ou localização.
- **Erros da origem × do armazenamento:** leituras da origem que falham viram
  `SourceUnavailableException` (sem causa); escritas passam pelo store, que
  já tipa `StorageFull`/`ValidationFailed`/`Io`. Códigos persistidos:
  `SOURCE_UNREADABLE`, `UNSUPPORTED_TYPE`, `STORAGE_FULL`,
  `VALIDATION_FAILED`, `STORAGE_ERROR`, `INTERNAL_ERROR`, `CANCELLED`,
  `INTERRUPTED`.
- **Depois de tentar o registro, nada é apagado em falha:** se a transação
  confirmou e a chamada falhou depois, apagar deixaria uma linha sem objeto.
  O importador consulta a operação: se está em `READY_TO_DELETE_ORIGINAL`, o
  resultado é "importada"; senão a operação vira `FAILED` e os objetos sem
  linha ficam para a manutenção de órfãos (ADR 0010, D3). O registro roda em
  `NonCancellable`; o cancelamento pelo usuário é recusado a partir dele.
- **Ocupado pelo estado publicado:** `start` recusa enquanto o estado é
  `Running`; o job publica o resultado como último passo, sob o mesmo lock.
- **Progresso:** `VaultObjectStore.write` ganhou `WriteProgress` (bytes de
  texto claro cifrados, depois validados); o importador publica a cada 1 MiB.
- **Diálogos** são janelas separadas: `SecureFlagPolicy.SecureOn` explícito.
- **Pacote `feature/mediaimport`:** `import` é palavra-chave do Kotlin, então
  o pacote previsto na seção 3.3 da spec (`feature/import`) mudou de nome.
- **`RoomMediaRepository.add`** recebe `objectName`, `thumbnailName` e
  `contentSha256` (nomes reservados no store); não gera mais nomes.

## API

| Tipo | Papel |
|---|---|
| `MediaImporter` (`data/media`) | fluxo, estado, cancelamento, prévia, `reconcileOperations()` |
| `MediaImportGateway` | contrato da UI (`state`, `selectionToken`, `start`, `cancel`, `dismissResult`, `readThumbnail`) |
| `MediaSource`, `ContentMediaSource`, `SourceMetadata` | leitura da URI e metadados não identificadores |
| `ThumbnailGenerator`, `AndroidThumbnailGenerator` | D1 |
| `MimeSniffer`, `MediaType` | D7 |
| `ImportCatalog`, `RoomImportCatalog`, `CommitResult` | transação item + operação, dedupe |
| `ImportReconciler` | D4 |
| `VaultMigrations` (`core/database`) | D6 |
| `ImportViewModel`, `ImportDialogs` (`feature/mediaimport`) | progresso, cancelar, resultado |

`MediaItemDao.findByContentSha256`, `ImportOperationDao.unfinishedAfter`,
`MediaRepository.findByContentSha256` e
`ImportOperationRepository.listUnfinished` foram adicionados.

## Testes

- JVM (heap dos testes limitada a 256 MiB): `MimeSniffer` (todas as
  assinaturas, marcas `ftyp` principais e compatíveis, limite da caixa,
  provedor, cabeçalho curto); importador com fakes e store real em disco
  (fluxo completo e sequência de estados, fases e cancelável até o registro,
  tipo detectado × provedor, origem que falha no meio e que não abre, espaço
  cheio antes e durante, falha de validação, tipo não suportado sem criar
  diretório, fonte vazia, cancelamento, bloqueio na cifragem e depois do
  `rename`, reconciliação que ignora a importação ativa, falha no registro,
  duplicata na checagem prévia e só na transação, miniatura ausente,
  lançando exceção e grande demais, seleção de sessão anterior, fonte de
  512 MiB); reconciliador (todos os estados, operação ativa, URIs, paginação);
  `UnlockMaintenance` a cada desbloqueio; progresso do store; `ImportViewModel`.
- Instrumentados (ZF525JVG7R), container real com SQLCipher: migração v1→v2
  (helper e fábrica); imagem JPEG 1600×1200 com miniatura WebP 512×384;
  vídeo H.264 gerado com `MediaCodec`/`MediaMuxer` em diretório privado;
  duplicata; tipo não suportado; privacidade (só objetos, miniaturas e o
  journal do banco como arquivos novos, nenhum trecho do texto claro fora das
  fontes, nada no MediaStore, `tmp/` vazio); arquivo de 512 MiB com heap
  amostrada.
- As fontes dos testes instrumentados são URIs `file:` num diretório privado:
  o Photo Picker exige uma pessoa e inserir no MediaStore gravaria em
  armazenamento compartilhado. O caminho do picker é coberto pelo teste
  manual abaixo.

### Medição: arquivo grande

moto g86 5G, 2026-12-17, `LargeImportMemoryTest`: 512 MiB (cabeçalho `ftyp` +
bytes aleatórios), limite de heap do app 384 MiB. Duas execuções:
crescimento máximo da heap Java durante a importação ≈ 10,25 MiB e
≈ 19,55 MiB (amostras a cada 20 ms, lixo ainda não coletado incluído; o
teste exige < 64 MiB), 5,4 s e 5,2 s do início ao resultado (cifra, releitura e
`rename`). Sem miniatura (nenhum quadro extraível), como esperado por D1.

### Teste manual (Photo Picker real)

Executado pelo usuário no moto g86 5G em 2026-12-17, com sucesso: foto e
vídeo importados pelo picker real, com progresso, resultado com prévia,
reimportação da mesma foto reconhecida como "já estava no Vault" e originais
intactos na galeria do sistema.

## Riscos para o M7 (resolvidos no ADR 0012)

- **`createDeleteRequest` com URIs do picker:** confirmado que a URI do
  picker não é aceita. O M7 converte a URI do provedor local do picker no
  item do MediaStore com o mesmo id (verificado no aparelho) e trata as
  demais origens como não excluíveis (ADR 0012, D1-A).
- A concessão de leitura da URI do picker é temporária: depois que o
  processo morre, a conferência de um `ORIGINAL_DELETE_REQUESTED` costuma
  terminar em `DELETE_UNVERIFIED` (ADR 0012, D5).

## Consequências

- Esquema v2; toda mudança futura segue com migração testada.
- Itens importados ficam no banco e em `objects/`/`thumbs/`, mas só aparecem
  na galeria no M9; o carregamento de miniaturas (ADR 0013) já é usado na
  prévia e será usado na grade.
- Um objeto órfão de uma importação morta entre o `rename` e o registro fica
  até a próxima passada de manutenção (próximo processo), ou até existir o
  primeiro registro se a tabela estiver vazia (ADR 0010, D4).
