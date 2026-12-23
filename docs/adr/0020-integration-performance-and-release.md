# ADR 0020 — Lote, robustez, desempenho e release pessoal

**Status:** Aceita (M15, 2026-12-22). O usuário aprovou D1–D7, todas na
opção recomendada, em 2026-12-22, antes de qualquer código, conforme
`CLAUDE.md`, seção "Antes de qualquer alteração", item 4. Na mesma data ele
mudou o `applicationId` para `br.com.heavygo.maivault`. As "Escolhas de
implementação" derivam dessas decisões e não mudam nenhuma decisão aprovada.

## Contexto e escopo

O M14 terminou em `2ba27bb`. O M15 (spec, seção 10) valida o produto
completo no aparelho de referência e gera o release pessoal. A importação em
lote (RF-03, spec 9.6) nunca foi implementada: os ADRs 0011, 0012 e 0019 a
adiaram, e ela entra aqui.

Fora do escopo: serviço em segundo plano, lote persistido, lixeira, loja,
segundo aparelho. Formato cifrado v1 e esquema v3 preservados; nenhuma
migração nova.

## D1 — Importação em lote sequencial

**A — Escolhida.**

- `PickMultipleVisualMedia` até o limite do sistema, sem permissão.
- Itens processados um por vez pelo fluxo do ADR 0011. A `ImportOperation`
  de cada item é criada só na vez dele.
- Progresso por arquivo e total: "Mídia N de M", barra do arquivo e barra do
  lote.
- "Cancelar" mantém os itens concluídos e limpa o parcial.
- Bloqueio cancela o lote: o restante fica `Interrupted`.
- `keepScreenOn` só enquanto o lote roda.
- Resumo por item, identificado pela posição na seleção (nunca pelo nome).
- O lote vive só em memória; sem migração e sem serviço em segundo plano.

## D2 — Um único pedido de exclusão dos originais

**A — Escolhida.**

- No fim do lote, "Excluir originais" faz uma única
  `MediaStore.createDeleteRequest` com todos os itens excluíveis.
- Cada origem é aberta antes do pedido. A que sumiu fica fora do pedido
  (`SOURCE_GONE`); as demais passam a `ORIGINAL_DELETE_REQUESTED`.
- Duplicata: entra no pedido só depois de a cópia existente ser relida e
  decifrada (ADR 0012, D6).
- Depois do diálogo, cada origem é conferida individualmente (`DELETED`,
  `DECLINED`, `FAILED`, `UNVERIFIED`).
- O resumo mostra o motivo de cada original que ficou. "Manter originais"
  fecha cada operação como `ORIGINAL_KEPT`.

## D3 — Build debug separado

**A — Escolhida.**

- `applicationIdSuffix = ".debug"`, com o nome "Vault (debug)" em
  `src/debug/res`.
- IDs finais (mudança do usuário em 2026-12-22): `br.com.heavygo.maivault`
  e `br.com.heavygo.maivault.debug`. O `namespace` e os pacotes Kotlin
  continuam `dev.myvault`.
- Os dois convivem no aparelho. A suíte instrumentada (que apaga o Vault do
  app testado) só alcança o debug.
- O `dev.myvault` antigo foi desinstalado com a confirmação do usuário; não
  havia Vault no usuário 0.

## D4 — Chave de release

**A — Escolhida.**

- PKCS#12, RSA 4096, validade de 30 anos, em `~/.myvault-keys/` (`chmod
  700`, arquivo `600`), fora do repositório.
- Gerada pelo usuário com `keytool` no próprio terminal: a senha nunca passa
  pelo assistente.
- O caminho e o alias ficam em `~/.gradle/gradle.properties`; a senha vem da
  variável `MYVAULT_KEYSTORE_PASSWORD`, lida com `read -s`.
- Sem a variável, o release sai sem assinatura, e `check assembleRelease`
  continua rodando.
- v1 desligado, v2 e v3 ligados. Com `minSdk` 33 o APK 1.0.0 saiu só com
  v3, o que o `apksigner verify` confirmou; o v3 é suportado desde a API 28.
- Procedimento, duas cópias offline e "perder a chave = perder as
  atualizações": `docs/release.md`.
- **Alteração a pedido do usuário (2026-12-22, depois do 1.0.0):** a chave
  saiu de `~/.myvault-keys/` e foi para `signing/` dentro do projeto,
  pasta ignorada pelo git. Na mesma pasta fica o `release.sh`, também não
  versionado, que faz build, verificações e instalação.
  - Riscos aceitos: a chave acompanha cópias, backups e sincronizações da
    pasta do projeto, e um `git add -f` a versionaria.
  - Mitigação: o script recusa rodar se a pasta não estiver ignorada ou
    tiver algum arquivo rastreado.
  - O caminho e o alias saíram do `~/.gradle/gradle.properties` e são
    passados por `-P`.
  - A build assinada roda com `--no-configuration-cache`: o cache de
    configuração está ligado no projeto e guardaria em
    `.gradle/configuration-cache/` o valor lido do ambiente. O cache
    existente, gravado pela build do 1.0.0, foi apagado.

## D5 — Banco ilegível com o PIN certo

**A — Escolhida.**

- Quando o SQLCipher abre com a chave certa (o slot do PIN já validou) e o
  SQLite responde "file is not a database"/`SQLITE_NOTADB` ou
  "malformed"/`SQLITE_CORRUPT`, o portão vai para `DATABASE_UNREADABLE`.
- Esse estado mostra a tela bloqueante existente com uma mensagem própria
  ("O banco do Vault está danificado"). Não oferece ação destrutiva e não
  apaga nada.
- O estado é fixo até o processo reiniciar.
- Erros transitórios (`SQLITE_BUSY`, I/O) continuam como falha comum na tela
  de bloqueio.
- A biometria leva ao mesmo estado.

## D6 — Desempenho com biblioteca grande

**A — Escolhida.**

- Teste opt-in (`GalleryPerformanceTest`, `-e vaultPerf on`) popula 5 000
  itens reais no Vault debug:
  - JPEG 1600×1200 cifrado e miniatura WebP cifrada para cada item;
  - ~5 % de vídeos;
  - datas espalhadas por três anos.
- Mede `dumpsys gfxinfo` depois de flings pela grade.
- Critérios:
  - 0 quadros acima de 700 ms;
  - no máximo 10 % de quadros lentos ("Janky frames");
  - primeiras miniaturas até 1 s depois do desbloqueio;
  - PSS do 5º ciclo bloquear/desbloquear/rolar dentro de 15 % do 1º.
- Sem módulo novo nem dependência nova.

## D7 — Armazenamento cheio real

**A — Escolhida.**

- Teste opt-in (`DiskFullImportTest`, `-e vaultDiskFull on`) enche a
  partição com arquivos de preenchimento (`posix_fallocate`) no sandbox do
  app debug e os apaga no fim. Soma-se aos testes simulados do ADR 0010.
- Dois casos:
  - a partição enche durante a escrita: `STORAGE_FULL`, nenhum objeto
    deixado, operação reconciliada e uma importação seguinte funciona;
  - o volume já está cheio: recusa antes de qualquer escrita, pela reserva
    de 64 MiB.

## Escolhas de implementação

- `ImportState.Running` ganhou `itemIndex`, `itemCount` e `stopRequested`.
  Quando o item atual já está sendo registrado (não cancelável), "Cancelar"
  pede a parada depois dele em vez de interrompê-lo.
- `ImportState.Finished` carrega uma lista de resultados. A importação de
  uma mídia é um lote de um item, com a mesma UI de antes.
- `ImportReconciler.reconcile` recebe o conjunto de operações ativas: o item
  em andamento mais as operações da oferta do lote.
- Banco ilegível: `isUnreadableDatabase` percorre a cadeia de causas
  procurando `SQLiteDatabaseCorruptException` ou os marcadores de mensagem
  ("not a database", "malformed", códigos 26/11).
- Testes opt-in em duas fases (`ProcessDeathImportTest`): a fase 1 para num
  checkpoint (`encrypting`, `offer`, `deleting`), escreve um marcador e
  espera. O host roda `am force-stop`; a fase 2 desbloqueia e confere a
  reconciliação.
- Nenhum teste opt-in grava nome, caminho, URI ou conteúdo no logcat: só
  contagens, tamanhos e tempos.

## Falha intermitente do StorageMaintenanceTest (M14): causa e correção

A falha do M14 era intermitente: em `maintenanceRunsAfterUnlockOnly`, o
primeiro desbloqueio depois de trocar o container devolvia `Failed`.
Ocorreu uma vez a cada 4–40 execuções no aparelho.

Diagnóstico com logs temporários (removidos):

- A validação da abertura do banco recebia
  `SQLiteDatabaseLockedException` (código 5, `SQLITE_BUSY`).
- No momento do erro havia dois descritores abertos para `vault.db`.
  Logo depois do `close()` do container anterior, um continuava aberto.
- O dump do pool do SQLCipher tirado imediatamente antes do `close()`
  mostrava a única conexão adquirida, dentro de `BEGIN EXCLUSIVE;` →
  `SELECT * FROM room_table_modification_log WHERE invalidated = 1`. Era
  a atualização assíncrona do `InvalidationTracker`, que o Room dispara
  depois de toda transação de escrita (aqui, o `INSERT` feito 25 ms
  antes).
- Um `close()` que cai dentro dessa atualização deixa a conexão nativa
  aberta, com o lock exclusivo, até o processo morrer. A abertura
  seguinte espera os 2,5 s do busy timeout e falha.

O problema também existe em produção, não só no teste: bloquear logo depois
de uma escrita (importação, exclusão, mover) faria todo desbloqueio seguinte
no mesmo processo falhar até o processo ser encerrado.

Correção:

- `VaultDatabaseHandle.close()` faz uma leitura (`SELECT 1`) antes de
  `RoomDatabase.close()`.
- A leitura espera pela única conexão, portanto pela atualização em
  andamento. Uma escrita dispararia outra atualização.
- O fechamento continua fora da main thread (ADR 0009, D2). As chaves
  continuam apagadas na hora do bloqueio.
- No teste, `VaultApplication.replaceContainer` também espera o
  fechamento do banco e o fim do escopo do container anterior antes de
  instalar o novo.

Evidência:

- Antes da correção, falhas nas execuções 23, 42, 3, 6 e 4 de loops
  independentes.
- Depois, 40 de 40 execuções seguidas sem falha. Sem correção, isso
  aconteceria por acaso com probabilidade de ~6 %.
- `VaultDatabaseCloseTest` (5 casos) cobre fechar com transação em
  andamento, logo após escrita, sob uso concorrente e após cancelamento,
  e reabrir o arquivo. Os cenários sintéticos não reproduzem a corrida
  sozinhos: ela só apareceu pelo caminho de bloqueio do app.

## Testes

JVM (`./gradlew check`):

- `MediaImporterTest`, 10 casos novos de lote:
  - ordem da seleção e operação criada na vez de cada item;
  - cancelar mantém os concluídos e limpa o parcial;
  - cancelar durante o registro para o lote depois do item atual;
  - bloqueio interrompe o restante;
  - um pedido do sistema para todos os excluíveis, com conferência
    individual;
  - origem que sumiu fica fora do pedido;
  - manter os originais mantém o resumo aberto;
  - duplicata dentro do lote;
  - bloqueio com a oferta aberta;
  - seleção vazia.
- `ImportViewModelTest`: posição no lote e fração total.
- `ImportReconcilerTest`: conjunto de operações ativas.
- `VaultAccessTest`: banco ilegível com o PIN certo leva ao estado próprio.
- `UnreadableDatabaseTest`: classificação das exceções do SQLite.
- `VaultSessionTest`: `awaitPendingClose`.

Instrumentados da suíte normal:

- `OriginalDeletionFlowTest.batchDeletesEveryOriginalWithOneSystemDialog`:
  3 imagens do MediaStore e 1 arquivo, um diálogo real do sistema,
  "Permitir".
- `GalleryImportFlowTest.batchShowsProgressKeepsTheScreenOnAndSummarizesEachItem`.
- `DatabaseCorruptionTest`: primeira página e páginas seguintes danificadas;
  PIN certo → tela "O banco do Vault está danificado"; arquivo e slot
  inalterados.
- `VaultDatabaseCloseTest`.

"Arquivo corrompido" já era coberto por `ViewerFlowTest`, `PlayerFlowTest`,
`VaultImageLoaderTest` e `EncryptedVideoPlaybackTest`.

Opt-in no aparelho (comandos no README):

- `ProcessDeathImportTest`: duas fases com `am force-stop`, nos pontos
  `encrypting`, `offer` e `deleting`.
- `DiskFullImportTest`: armazenamento cheio real.
- `LargeMediaImportTest`: arquivo acima de 2 GiB e vídeo de 20 minutos.
- `GalleryPerformanceTest` mais `docs/gallery-perf.sh`: 5 000 itens.
- `UpgradeFromM13Test`: depois de semear um Vault com um build do commit
  `6dd039c` (M13, esquema v2, `versionCode` 1) e instalar este build por
  cima com `install -r`.

## Resultados (moto g86 5G, Android 17, 2026-12-22)

Processo encerrado (`am force-stop` na fase 1, desbloqueio na fase 2):

| Ponto | Estado da operação depois | Item | Original | Temporários |
|---|---|---|---|---|
| `encrypting` (1 GiB, no meio da cifragem) | `FAILED`/`INTERRUPTED` | nenhum, nada renomeado | SHA-256 intacto | parcial presente antes; 0 depois da manutenção |
| `offer` (oferta de exclusão aberta) | `ORIGINAL_REMAINS` | 1, decifra para o SHA-256 da origem | intacto | 0 |
| `deleting` (pedido feito, diálogo sem resposta) | `ORIGINAL_REMAINS`/`DELETE_FAILED` | 1, decifra igual | intacto | 0 |

`sourceUri` é limpo nos três casos.

Armazenamento cheio real (partição de 464 GB enchida no sandbox do debug):

- Volume já cheio (28 MB livres, 134 MB alocáveis): recusa antes de
  qualquer escrita.
- Partição enchendo durante a escrita (1,6 MB livres): `STORAGE_FULL`,
  nenhum objeto, operação reconciliada; a importação seguinte funciona.
- O preenchimento é apagado no fim.
- A primeira execução revelou que um provider do APK de teste roda no
  processo do pacote de teste, sem a stdlib do Kotlin. O provider foi
  reescrito em Java, e `setUp` apaga preenchimento de execuções
  abortadas.

Arquivos grandes:

- 2,16 GiB (2 315 255 808 bytes): escrita da origem 8,0 s, importação
  24,8 s, verificação completa 10,1 s. Os últimos 64 KiB, além de 2^31,
  são lidos pelo canal com seek e conferem com a origem.
- Vídeo de 20 minutos gerado no aparelho (102 MiB, H.264 320×240):
  importado com miniatura. Seeks para 50/10/90/98/30 % em 123–145 ms; a
  reprodução continua.

Upgrade M13 → 1.0.0:

- Vault semeado pelo build do M13: 3 fotos, 1 vídeo, 1 pasta.
- `install -r` do build atual, depois desbloqueio com o mesmo PIN.
- `user_version` passa a 3 e `app_settings` existe.
- Os 4 itens, a pasta e as miniaturas continuam; cada conteúdo decifra
  para o SHA-256 original.

Procedimento do upgrade (repetível):

1. `git worktree add --detach <dir> 6dd039c`.
2. Na worktree, trocar só o `applicationId` para
   `br.com.heavygo.maivault.debug`.
3. Acrescentar um teste descartável que cria o Vault com o PIN dos testes,
   importa as mídias, cria a pasta e grava IDs e SHA-256 em
   `no_backup/test-upgrade/state.properties`.
4. Desinstalar o debug atual. Instalar os APKs do M13 e rodar o teste
   descartável.
5. `adb install -r` dos APKs atuais e
   `UpgradeFromM13Test -e vaultUpgrade verify`.
6. Remover a worktree. O teste descartável não entra no repositório.

Biblioteca de 5 000 itens (395 MB de conteúdo, populada em 170 s):

| Medida | Debug (debuggable, sem R8) | Mesmo código não depurável com R8 (2 execuções) | Critério |
|---|---|---|---|
| Desbloqueio → primeiras miniaturas | 948/953/950 ms | — | ≤ 1 s |
| Quadros nos flings (60 flings) | 1 072, 23,1 % lentos, p50 53 ms, p90 150 ms | 5 142 e 4 914, 0,02 % lentos, p50 7 ms, p90 13–14 ms, p99 48–53 ms | ≤ 10 % |
| Quadros acima de 700 ms | 0 | 0 e 0 | 0 |
| PSS 1º → 5º ciclo | 327 → 343 MB (outra execução: 323 → 466) | 395 → 344 e 286 → 273 MB | ≤ +15 % |

- O critério de quadros vale para código compilado como o release: o
  build depurável sem R8 executa o Compose várias vezes mais devagar.
- A medição usou o variant debug com `isDebuggable = false`, R8 e as
  regras do release, como mudança local e temporária. Ele foi instalado
  por cima, o que mantém a biblioteca; depois a mudança foi revertida.
- A variação de PSS entre ciclos está toda na linha "Graphics" (143–209
  MB de buffers de miniaturas em hardware). Java heap (12–20 MB) e heap
  nativo (49–63 MB) ficam estáveis. No debug, uma das execuções passou do
  limite pela mesma linha.
- Os flings não são medidos dentro do teste instrumentado: sob a regra do
  Compose, as animações rodam no relógio de teste e os swipes injetados
  não rolam a grade (2 quadros). Por isso `docs/gallery-perf.sh` mede no
  app iniciado normalmente, com o PIN digitado no teclado da tela.

Passos manuais (usuário, 2026-12-22, debug instalado e conferido com
`pm path`):

- Lote pelo Photo Picker: 4 imagens de teste em `Pictures/VaultTest`, com
  "Mídia N de 4" e o resumo. "Excluir originais" mostrou **um** diálogo do
  sistema; depois de "Permitir", as 4 linhas sumiram do MediaStore e a
  pasta ficou vazia (conferido por `adb`).
- Vídeo longo real da câmera: importado com "Manter original",
  reproduzido com seeks.
- Digital: desbloqueio depois de bloquear pelo Home.
- Reinicialização do aparelho: depois de desbloquear o aparelho, o Vault
  abriu bloqueado e o PIN restaurou a galeria completa (o `uptime` do
  aparelho confirmou o reboot).
- Todos os passos funcionaram, segundo o usuário.

Suíte completa:

- `./gradlew spotlessCheck check assembleRelease`: 597 testes JVM, 0
  falhas; lint sem erro. Uma execução anterior falhou no lint por um
  arquivo gerado pelo KSP ausente, resíduo do build temporário de
  medição; passou depois de `clean`.
- `./gradlew connectedDebugAndroidTest`: 192 testes, 0 falhas, 14
  pulados (os opt-in).

Release 1.0.0:

- Chave gerada pelo usuário com `keytool` no próprio terminal. O build
  assinado também rodou lá, com a senha lida por `read -s`.
- `apksigner verify`: v3 verdadeiro; certificado CN=Vault pessoal, RSA
  4096, SHA-256
  `b231fbafb9a9e6e5389a0a7e9c2f3be53b83fc699e60c4a0f5d06fdddbcf1d23`.
- `aapt2`: `br.com.heavygo.maivault`, `versionCode` 2, 1.0.0, rótulo
  "Vault", só `arm64-v8a`. Permissões: `HIDE_OVERLAY_WINDOWS`,
  `USE_BIOMETRIC` e a do receiver do androidx.core.
- `dexdump`: 0 referências a `android/util/Log`.
- Instalado no aparelho ao lado do debug. Flags sem `DEBUGGABLE`.
- `am start -W`: início a frio em 427 ms, tela "Antes de começar", sem
  crash no logcat.

## Consequências

- O Vault tem um release instalável e atualizável só com a chave pessoal.
  Perder a chave obriga a desinstalar e perder o conteúdo.
- `VaultDatabaseHandle.close()` espera a atualização do invalidation
  tracker em andamento antes de fechar. Corrige o `SQLITE_BUSY` permanente
  depois de bloquear logo após uma escrita.
- Medições de quadros valem só em código não depurável com R8. O build
  debug serve para correção, não para desempenho.
- O lote não sobrevive a um processo morto: os itens já concluídos ficam no
  Vault; o item em curso é reconciliado no próximo desbloqueio; os itens
  restantes precisam ser escolhidos de novo.
