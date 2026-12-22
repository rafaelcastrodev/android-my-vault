# ADR 0007 — Banco local: Room 3 + SQLCipher e modelo de dados

**Status:** Aceita (M2, 2026-12-17) — decisões D1–D5 aprovadas antes da
implementação; detalhes de implementação abaixo verificados no aparelho.

> **Atualização do M9 (ADR 0014):** as consultas de página passaram de
> `sortDate < ? OR (sortDate = ? AND id < ?)` para o row value
> `(sortDate, id) < (?, ?)` (constantes em `MediaPageSql`). No SQLCipher do
> aparelho a forma antiga percorria o índice desde o início (`SCAN`) e, no
> escopo de pasta, só usava `folderId` como faixa; a nova é uma busca por
> faixa nos dois índices. Sem migração. A paginação com a conexão única foi
> medida (página de 40 entre 1,3 e 12 ms conforme o estado do aparelho, igual
> no topo e a 9 000 linhas); o WAL continua desligado. D1–D5 não mudaram.

## Contexto

O M2 persiste pastas, mídias e operações de importação (spec 6). O ADR 0004
escolheu SQLCipher para cifrar o banco inteiro e deixou para o M2 verificar
compatibilidade com o Room atual, licença e ausência de permissões. Room 3
exige um `androidx.sqlite.SQLiteDriver`, KSP e gera só Kotlin.

## Decisão

### D1 — Bibliotecas

| Item | Valor |
|---|---|
| Room | `androidx.room3` 3.0.3 (`room3-runtime`, `room3-compiler` via KSP, plugin `androidx.room3`, `room3-testing`) |
| Esquema exportado | `app/schemas/dev.myvault.core.database.VaultDatabase/<versão>.json` (o plugin também o injeta como asset dos testes instrumentados) |
| KSP | 2.3.16 — compila com Kotlin 2.5.0 / Kotlin embutido do AGP 9.5.3 (verificado no build) |
| SQLCipher | `net.zetetic:sqlcipher-android` 4.22.0, `SQLCipherDriver` |
| Coroutines | `kotlinx-coroutines-android` 1.11.0 declarado no app (antes transitivo 1.9.0) |
| Serialization | `kotlinx-serialization-core` 1.13.0 declarado no app (antes transitivo 1.7.3) |

As duas últimas linhas existem porque o APK de teste instrumentado resolve
bibliotecas compartilhadas contra o classpath do app: `kotlinx-coroutines-test`
1.11.0 e `room3-testing` (que usa `kotlinx-serialization-json` 1.8.1) falhavam
com `NoSuchMethodError`/`AbstractMethodError` contra as versões antigas.

Manifesto mesclado após as dependências: nenhuma permissão nova
(`verify{Debug,Release}ManifestPrivacy` passa; única permissão é a
`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` do próprio app).

### Configuração do driver (implementação)

- `SQLCipherDriver(chave, hook, handler, enableWriteAheadLogging = false)` e
  Room com `JournalMode.TRUNCATE`. Motivo: o driver declara
  `hasConnectionPool() = true` e usa o pool interno do SQLCipher. Em WAL, o
  SQLCipher abre conexões extras e, ao reconfigurar, reaplica
  `foreign_keys` a partir da própria configuração (desligado), de modo que o
  `PRAGMA foreign_keys = ON` emitido pelo Room no `onOpen` não valeria para
  todas as conexões. Com journal de rollback há uma conexão só. Testes
  confirmam `PRAGMA foreign_keys = 1`, rejeição de FK inválida e `SET NULL`.
  O journal também é cifrado pelo SQLCipher.
- `DatabaseErrorHandler`: o padrão do SQLCipher (`DefaultDatabaseErrorHandler`)
  **apaga o arquivo do banco** em "corrupção", o que inclui abrir com chave
  errada (verificado no bytecode: `onCorruption` → `deleteDatabaseFile`). O app
  usa `KeepFileOnErrorHandler`, que não faz nada; o erro chega ao chamador.
  Teste: abrir com chave errada falha e o arquivo fica byte a byte igual.
- Log do SQLCipher: o alvo padrão escreve o caminho do banco no logcat em
  erros; o app troca por `NoopTarget` ao carregar a biblioteca nativa.
- `System.loadLibrary("sqlcipher")` uma vez por processo, antes de abrir.

### D2 — Chave bruta

- A chave de 256 bits é passada como os bytes ASCII de `x'<64 hex>'`, montados
  direto num `ByteArray` (sem `String`). O SQLCipher a usa como chave bruta,
  sem PBKDF2; o salt continua no cabeçalho do arquivo.
- Prova (teste instrumentado): com `PRAGMA kdf_iter = 1` no hook **pós-chave**,
  o banco do app abre; um banco de controle criado com passphrase comum falha
  com a mesma alteração e abre sem ela. Observação: no hook **pré-chave** o
  `kdf_iter` é ignorado (o controle abriu), por isso o teste usa o pós-chave.

### D3 — `cipher_memory_security = ON`

- Executado no hook pré-chave (cobre também o material da chave). Teste
  confirma `PRAGMA cipher_memory_security = 1`.
- Observado: depois de ligado num processo, executar `OFF` não tem efeito (o
  valor lido continua 1). A comparação de custo exige um processo por modo.
- Medição no aparelho: ver "Medição D3" abaixo.

### D4 — Fábrica com chave injetada

- `VaultDatabaseFactory.open(context, arquivo, chaveBruta)` devolve um
  `VaultDatabaseHandle`. A fábrica guarda uma cópia formatada da chave (o
  driver mantém a referência para reabrir conexões) e a zera em `close()`; o
  chamador zera o próprio array.
- Local padrão: `noBackupFilesDir/vault/vault.db` (ADR 0004). No M2 o app não
  abre o banco em runtime nem há chave de produção; testes usam chaves
  aleatórias descartáveis. Origem da chave do banco: definida no M3 (ADR 0008,
  D2): chave independente, guardada no payload do slot junto com a DEK.
  Sem framework de DI.

### D5 — Política de metadados e modelo

Banco inteiro cifrado; colunas em claro dentro dele; nenhuma coluna de nome,
caminho ou URI original da mídia.

**`folders`**

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | TEXT PK | UUID v4 |
| `name` | TEXT | NFC, trim, não vazio, ≤ 64 code points |
| `nameKey` | TEXT, índice único | `name.lowercase(Locale.ROOT)`; implementa "único case-insensitive" |
| `createdAt`, `updatedAt` | INTEGER | epoch ms |

`nameKey` não estava na lista aprovada: `COLLATE NOCASE` do SQLite só dobra
ASCII ("Família" e "FAMÍLIA" seriam distintos). Limite: dobra simples de caixa
Unicode (ex.: "ß" ≠ "SS").

**`media_items`**

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | TEXT PK | UUID v4 |
| `folderId` | TEXT, FK → `folders.id` `ON DELETE SET NULL` | nulo = sem pasta |
| `objectName` | TEXT, único | 128 bits de `SecureRandom` em hex |
| `thumbnailName` | TEXT, único, anulável | idem |
| `mimeType`, `mediaKind` (`IMAGE`/`VIDEO`), `fileSize` | | |
| `originalDate` | INTEGER anulável | epoch ms |
| `importedAt` | INTEGER | epoch ms |
| `sortDate` | INTEGER | `originalDate ?: importedAt` |
| `durationMs`, `width`, `height` | anuláveis | |
| `encryptionVersion` | INTEGER | `formatVersion` do ADR 0002 |
| `status` | TEXT | `READY`/`ERROR` |
| `contentSha256` | BLOB anulável, índice único | SHA-256 do texto claro (esquema v2, M6, ADR 0011 D6); nulo em linhas do v1 |

Índices: `(sortDate, id)` e `(folderId, sortDate, id)` — o `id` entra como
desempate do keyset; `objectName`, `thumbnailName` e `contentSha256` únicos.
Desde o M6 os nomes físicos vêm das reservas do `VaultObjectStore`
(`NewMediaItem.objectName`/`thumbnailName`); o repositório não os gera mais.

**`import_operations`**: `id`, `sourceUri` (anulável), `mediaItemId` (FK →
`media_items.id` `ON DELETE SET NULL`), `status`, `createdAt`, `updatedAt`,
`errorCode`. Índices em `status` e `mediaItemId`.

- `sourceUri` é anulada na mesma transação que leva a operação a estado
  terminal (`COMPLETED`, `ORIGINAL_REMAINS`, `FAILED`);
  `clearTerminalSourceUris()` limpa linhas terminais que ainda tenham URI.
- `errorCode` aceita só `[A-Z][A-Z0-9_]{0,47}`: não comporta caminho nem URI.
  Códigos em uso: os do M6 (ADR 0011) e, desde o M7, os motivos de
  `ORIGINAL_REMAINS` depois do registro: `ORIGINAL_KEPT`,
  `DELETE_UNSUPPORTED`, `DELETE_DECLINED`, `DELETE_FAILED`,
  `DELETE_UNVERIFIED`, `SOURCE_GONE` (ADR 0012). Nenhum exige migração.
- Enums gravados como códigos explícitos (`DatabaseConverters`); renomear uma
  constante Kotlin não altera o valor persistido.
- Hash SHA-256 do conteúdo: adicionado no M6 pela migração v1→v2 (ADR 0011, D6).

**Máquina de estados da importação** (`ImportStateMachine`)

| De | Para |
|---|---|
| `SELECTED` | `COPYING`, `FAILED` |
| `COPYING` | `ENCRYPTING`, `FAILED` |
| `ENCRYPTING` | `VERIFYING`, `FAILED` |
| `VERIFYING` | `READY_TO_DELETE_ORIGINAL`, `FAILED` |
| `READY_TO_DELETE_ORIGINAL` | `ORIGINAL_DELETE_REQUESTED`, `ORIGINAL_REMAINS` |
| `ORIGINAL_DELETE_REQUESTED` | `COMPLETED`, `ORIGINAL_REMAINS` |
| terminais | — |

Depois da validação a cópia do Vault existe, então falha ou cancelamento
termina em `ORIGINAL_REMAINS`, nunca em `FAILED` (spec 8).
Desde o M7 (ADR 0012), `ORIGINAL_DELETE_REQUESTED` é gravado antes de abrir o
diálogo de exclusão do sistema, e `COMPLETED` só quando abrir a origem depois
do pedido lança `FileNotFoundException`; os demais desfechos terminam em
`ORIGINAL_REMAINS` com o motivo em `errorCode`.
`READY_TO_DELETE_ORIGINAL`, `ORIGINAL_DELETE_REQUESTED` e `COMPLETED` exigem
`mediaItemId`.

**Listagem**: keyset com limite (1–200 por página), sem `getAll()`. Mídias por
`(sortDate, id)` nos dois sentidos e nos escopos todas / sem pasta / pasta;
pastas por `nameKey`. Paging 3 (`PagingSource`) fica para o M9.

## Medição D3

moto g86 5G, 2026-12-17, `MemorySecurityBenchmarkTest`: um modo por processo,
alternando OFF/ON 3 vezes, 60 s de pausa entre rodadas, aquecimento de 100
registros descartado. Tempos em ms.

| Rodada | Modo | 1000 inserções, 1 transação cada | 1000 inserções, 1 transação | 2000 linhas em páginas de 40 | 1000 leituras por id |
|---|---|---|---|---|---|
| 1 | OFF | 5 621 | 433 | 120 | 385 |
| 1 | ON | 38 648 | 559 | 650 | 2 814 |
| 2 | OFF | 38 884 | 493 | 617 | 2 760 |
| 2 | ON | 34 612 | 555 | 671 | 2 640 |
| 3 | OFF | 38 230 | 490 | 599 | 2 777 |
| 3 | ON | 36 902 | 586 | 659 | 2 739 |

Leitura:
- A rodada 1 OFF ficou cerca de 7× mais rápida que todas as outras, incluindo
  as OFF seguintes. A diferença não vem do PRAGMA: é um estado do aparelho
  (provavelmente frequência de CPU/armazenamento) que não foi identificado. A
  mesma alternância rápida → lenta apareceu numa execução anterior, com o
  PRAGMA OFF confirmado em todas as rodadas.
- Comparando só as rodadas no mesmo estado (2–3 OFF vs. 1–3 ON):
  transação única +15% (492 → 567), paginação +9% (608 → 663), leitura por id
  e inserções em transações separadas sem diferença acima do ruído (estas são
  dominadas pelo `fsync` de cada commit).
- Decisão: custo baixo; `cipher_memory_security` fica ON (D3).
- No estado lento, uma página de 40 itens leva ~13 ms e um commit isolado
  ~37 ms. Reavaliar no M9 (paginação) e no M15 (lote grande).

## Licença do SQLCipher

SQLCipher Community Edition, licença "BSD-style" (URL declarada no POM:
`https://www.zetetic.net/sqlcipher/license/`; termos verificados em
2026-12-17): exige atribuição e reprodução do aviso de licença na interface
e/ou nos materiais do app. Registrado no README; exibido no app desde o M14
(tela "Licenças", ADR 0019, D4).

## Consequências

- Uma conexão só: leituras esperam escritas. Reavaliar WAL no M9 se a
  paginação sofrer, garantindo `foreign_keys` em todas as conexões.
- O APK de release passava a incluir `libsqlcipher.so` para quatro ABIs
  (~7,8 MB descompactados). Desde o M14, o release só inclui `arm64-v8a`
  (ADR 0019, D5).
- Mudanças de esquema exigem migração Room testada com `MigrationTestHelper`
  sob SQLCipher (regra 16 da spec); o esquema atual é validado por teste.
- **Esquema v2 (M6, ADR 0011):** `media_items.contentSha256` com índice único,
  migração manual `VaultMigrations.MIGRATION_1_2`, testada com o helper e com
  a abertura de um banco v1 pela fábrica de produção.
- Exclusão de mídia no M2 remove só o registro; arquivos físicos são M5/M13.
  **Feito no M13 (ADR 0018):** `MediaRepository.delete(ids)` apaga as linhas
  numa transação, em lotes de 500 IDs, e devolve os nomes físicos lidos na
  mesma transação; os arquivos são apagados depois do commit. A FK
  `import_operations.mediaItemId … ON DELETE SET NULL` anula a referência.
  Esquema v2 mantido, sem migração.
- **Esquema v3 (M14, ADR 0019, D2):** tabela `app_settings(key TEXT PRIMARY
  KEY, value TEXT)` para o tempo de bloqueio e a ordem da galeria. A migração
  `MIGRATION_2_3` só cria a tabela. Ela é testada com `MigrationTestHelper`
  (2→3 e 1→3) e abrindo um banco v2 real pela fábrica de produção.
