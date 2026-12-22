# ADR 0017 — Pastas e gerenciamento da biblioteca

**Status:** Aceita (M12, 2026-12-22). O usuário aprovou D1–D5, todas na
opção A, em 2026-12-22, antes de qualquer código, conforme `CLAUDE.md`,
seção "Antes de qualquer alteração", item 4. As "Escolhas de
implementação" derivam dessas decisões e dos detalhes fixos do pedido do
M12; não mudam nenhuma decisão aprovada.

## Contexto e escopo

O M11 terminou em `e46ac86`. O esquema v2 (ADR 0007) já tinha a tabela
`folders` (nome NFC até 64 code points; `nameKey` único =
`lowercase(Locale.ROOT)`), `media_items.folderId` com FK `ON DELETE SET NULL` e o índice
`(folderId, sortDate, id)`. Os casos de uso de criar/renomear pasta e de
mover mídias (`MoveMediaUseCase`, lotes de 500 IDs numa transação) já
existiam desde o M2, sem UI. A aba Pastas era um placeholder.

O M12 entrega a UI de pastas, a grade de uma pasta, a seleção múltipla, a
ação "Mover para pasta" no visualizador e no player e a navegação do
visualizador restrita ao escopo de onde foi aberto.

Fora do escopo: excluir mídias do Vault (M13) e importar direto para a
pasta aberta. Esquema v2 e formato cifrado v1 preservados; nenhuma
migração.

## D1 — Aba Pastas e pasta aberta

**A — Escolhida.** A aba é uma lista: a entrada fixa "Sem pasta" e depois
as pastas por nome (ícone, nome, contagem). FAB "Nova pasta"; renomear e
excluir no menu de cada linha. Tocar abre a rota nova
`VaultRoute.FolderContent(scope)` acima de `Folders`, que reaproveita a
grade da galeria: escopo próprio, a ordem global compartilhada
(`GalleryOrderStore`), cabeçalho por mês, título com nome e contagem,
renomear/excluir na barra. Chave de conteúdo fixa no Navigation 3
(`clazzContentKey = { "folder" }`); ID e nome da pasta só em memória.
Sem capa de pasta.

## D2 — Lista de pastas e contagens

**A — Escolhida.** Paging 3 por keyset em `nameKey`, com uma subconsulta
`COUNT(*)` correlacionada por linha (atende pelo índice
`(folderId, sortDate, id)`), invalidada pelo `InvalidationTracker` em
`folders` e `media_items`. Sem coluna desnormalizada e sem migração.

## D3 — Seleção múltipla e destino

**A — Escolhida.** Seleção em "Todas as mídias", na pasta aberta e em
"Sem pasta". Toque longo entra em seleção, toque alterna, barra
contextual com contagem, "Mover" e cancelar; voltar sai da seleção. A
seleção é um conjunto de IDs só em memória no ViewModel, limpo no
bloqueio e depois de mover. O destino é uma `ModalBottomSheet` com
`SecureFlagPolicy.SecureOn`: "Sem pasta", pastas paginadas e "Nova
pasta…" (cria e move). Uma transação em lotes de 500 IDs; resultado num
snackbar. Sem "selecionar tudo".

## D4 — Mover no visualizador e no player; escopo do visualizador

**A — Escolhida.** Ação "Mover para pasta" no visualizador e no player,
com a mesma folha; a tela continua no item depois de mover. O
visualizador aberto a partir de uma pasta ou de "Sem pasta" navega
anterior/próxima só nesse escopo, com consultas IMAGE keyset novas por
pasta e por "sem pasta", conferidas com `EXPLAIN QUERY PLAN`.

## D5 — Diálogo de nome de pasta

**A — Escolhida.** Diálogo com `SecureFlagPolicy.SecureOn`; o texto
digitado fica no ViewModel (nunca em `rememberSaveable` ou `Bundle`);
correção automática desligada; `IME_FLAG_NO_PERSONALIZED_LEARNING` pedido
via `InterceptPlatformTextInput`.

**O teclado pode ignorar a flag.** `IME_FLAG_NO_PERSONALIZED_LEARNING` e
`autoCorrectEnabled = false` são pedidos ao IME, não garantias: um teclado
de terceiros pode aprender ou sincronizar o que é digitado mesmo assim. O
teste instrumentado prova que o `EditorInfo` entregue à plataforma leva a
flag e não leva `TYPE_TEXT_FLAG_AUTO_CORRECT`; não prova o comportamento do
teclado instalado.

## Escolhas de implementação

### Dados

- `FolderPageSql.AFTER`/`BEFORE`: `SELECT f.…, (SELECT COUNT(*) FROM
  media_items m WHERE m.folderId = f.id) AS itemCount FROM folders f
  WHERE f.nameKey > ? ORDER BY f.nameKey ASC LIMIT ?` (e o simétrico
  `<`/`DESC`). `FolderPagingSource` segue a estrutura do
  `MediaPagingSource` (ADR 0014): refresh centrado na âncora, metade antes
  e o resto a partir dela; sessão fechada vira `GalleryLockedException`,
  outras falhas `GalleryLoadException` (mensagem genérica).
- Novas consultas de mídia (`MediaPageSql`): `PHOTO_FOLDER_DESC/ASC`
  (`folderId = ? AND mediaKind = 'IMAGE' AND (sortDate, id) < / > (?, ?)`),
  `PHOTO_UNFILED_DESC/ASC` (`folderId IS NULL …`), `COUNT_FOLDER`,
  `COUNT_UNFILED`, `COUNT_ALL` e `UNFILE`.
- Excluir pasta: transação explícita `UPDATE media_items SET folderId =
  NULL WHERE folderId = ?` e depois `DELETE` da pasta
  (`RoomFolderRepository.delete`). O `UPDATE` explícito garante a
  invalidação de `media_items` no tracker sem depender de a ação da FK
  disparar os gatilhos do Room. A FK `ON DELETE SET NULL` continua como
  rede de segurança.
- `LibraryAccess` ganhou `folders` (`RoomFolderRepository` da sessão) e
  `folderChanges` (tracker em `folders` + `media_items`).
  `MediaRepository.photoNeighbor` e `count` recebem `MediaScope`
  (`All`, `Unfiled`, `InFolder(id)`).
- Pastas são virtuais: mover é um `UPDATE` de `folderId`; nenhum objeto
  cifrado é copiado, movido ou reescrito.

### Estado e ViewModels

- `FolderEditor` (diálogo de nome e confirmação de exclusão) e
  `FolderMover` (folha de destino) são state holders sem Android, donos de
  `StateFlow`s, criados por ViewModels: `FoldersViewModel`,
  `GalleryViewModel` (que também cobre a pasta aberta, com
  `scope: MediaScope`) e `MoveToFolderViewModel` (visualizador e player).
- O texto do diálogo é um `mutableStateOf` dentro de
  `FolderNameDialogState`, no ViewModel; o `TextField` recebe valor e
  callback.
- Cada mudança de sessão (bloqueio/desbloqueio) limpa seleção, folha,
  diálogos e mensagens (`reset()`), além de a pilha ser redefinida.
- Toda leitura e escrita roda em `Dispatchers.IO`; um resultado que chega
  depois do bloqueio é descartado.
- Mensagens: "N itens movidos para <pasta>", "pasta excluída" e erros
  genéricos, em snackbar. Nenhum nome de pasta, ID ou contagem vai para
  log; os `toString` de `FolderSummary`, `FolderCountRow`, `ScopeHeader`,
  `FolderDeleteRequest` e `FolderContent` omitem o nome.

### Navegação

- `VaultNavigator.openFolder(scope)` só empilha quando o topo é `Folders`
  e o escopo não é `All`; `closeFolder()` só desempilha quando o topo é
  `FolderContent`. `openPhoto(ref, order, scope)` guarda o escopo no
  `Viewer`.
- **Token por abertura.** Com a chave fixa `"folder"`, reabrir outra pasta
  logo depois poderia reaproveitar o ViewModel da entrada anterior durante
  a animação. Cada `FolderContent` recebe um contador em memória
  (`token`) e o ViewModel usa `viewModel(key = "folder-$token")`.
- Pasta excluída (por dentro ou por fora): o cabeçalho do escopo vira
  `gone` e a rota chama `closeFolder()`.

### Chaves sem dados privados no estado salvo

O teste do `Bundle` mostrou que o `LazyColumn` da lista de pastas, com a
chave igual ao ID da pasta, gravava o ID no estado salvo da activity
(o `SaveableStateHolder` dos lazy layouts usa a chave do item quando o
item guarda estado). A lista e a folha usam `OpaqueKeys`: um número por
ID, em memória, pelo tempo de vida do ViewModel. As chaves da grade
(`"<ordem>:<id>"`, ADR 0014) não aparecem no estado salvo nos testes
atuais.

### UI

- `FoldersScreen`: `Scaffold` com bloquear, FAB, snackbar e `LazyColumn`
  ("Sem pasta", pastas paginadas, rodapé de erro/carregando/dica de
  vazio). Contagem "Nenhum item" para zero (em pt-BR a regra de plural
  põe 0 em `one`).
- `FolderContentScreen`: `GalleryScreen` com título "nome (N)" ou "Sem
  pasta (N)", voltar, menu renomear/excluir (só para pasta), sem FAB de
  importar.
- `GalleryScreen`: `combinedClickable` (toque longo seleciona), marca de
  seleção com véu, semântica `selected`/`stateDescription`,
  `SelectionTopBar`, `BackHandler` enquanto há seleção; importar
  desabilitado durante a seleção.
- Janelas separadas com `SecureOn`: diálogo de nome, diálogo de exclusão,
  folha de destino e o `DropdownMenu` das linhas (`PopupProperties`).
- `InterceptPlatformTextInput` em Compose UI 1.13.1 não exige opt-in
  experimental (conferido no bytecode; compila sem `@OptIn`).
- Ícones novos (`ic_arrow_back`, `ic_check_circle_filled`, `ic_inbox`,
  `ic_more_vert`, `ic_radio_unchecked`): Material Icons (Apache 2.0),
  copiados do conjunto Vector Asset do Android Studio, sem `android:tint`.
- `ListItem` clicável e `rememberBottomSheetState` do Material 3 1.5.0
  (as variantes antigas estão depreciadas e o build trata avisos como
  erro).

## Validação

Testes JVM (fakes em memória):
`FolderPagingSourceTest`, `FoldersViewModelTest`, `FolderMoverTest`,
`GalleryViewModelTest` (escopo de pasta e "Sem pasta", cabeçalho com
contagem, seleção, mover limpa a seleção, bloqueio limpa seleção e folha),
`ViewerViewModelTest` e `SessionPhotoViewerTest` (vizinhos no escopo),
`VaultNavigatorTest` (pasta só acima de Pastas, token novo por abertura,
foto da pasta mantém a pasta abaixo e o escopo, bloqueio descarta a
pasta), `MediaPagingSourceTest`.

Instrumentados (moto g86 5G, Android 17, SQLCipher real):

- `FolderLibraryDatabaseTest`: 150 pastas (uma com 5 003 itens), páginas
  de 40 em ordem de `nameKey` com contagens iguais a um `LEFT JOIN … GROUP
  BY`, refresh centrado; excluir pasta leva os 50 itens para "Sem pasta" e
  emite nos fluxos do tracker (`media_items` e `folders` + `media_items`);
  mover 1 200 itens numa transação, e um `RAISE(ABORT)` por gatilho
  temporário no item 1 100 (terceiro lote) desfaz os dois lotes
  anteriores; vizinhos de foto por pasta e por "Sem pasta" pulando vídeos;
  planos das consultas novas.
- `FolderFlowTest` (Vault real, JPEGs cifrados): criar → selecionar dois
  itens → mover → contagens na aba → abrir a pasta → renomear → excluir por
  dentro (a rota fecha, "Sem pasta" com 3); `Bundle` salvo com o diálogo de
  renomear aberto sem o texto digitado, o nome, o ID da pasta e os IDs das
  mídias; mover pelo visualizador mantém a foto e grava `folderId`;
  anterior/próxima restritos a "Sem pasta" e à pasta; bloqueio com a folha
  aberta descarta seleção, folha e rota.
- `FolderNameDialogTest`: o `EditorInfo` que chega à plataforma tem
  `IME_FLAG_NO_PERSONALIZED_LEARNING` e não tem
  `TYPE_TEXT_FLAG_AUTO_CORRECT`.

### Resultados em 2026-12-22

`./gradlew spotlessCheck check assembleRelease`: sucesso; 494 testes JVM,
0 falhas. Manifesto mesclado de release: só `USE_BIOMETRIC` e a permissão
interna `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.

`./gradlew connectedDebugAndroidTest`: 147 testes, 4 ignorados (medições
opt-in), 1 falha em `StorageMaintenanceTest.maintenanceRunsAfterUnlockOnly`
(o desbloqueio por PIN devolveu `Failed`); a classe, que o M12 não altera,
passou ao rodar de novo isolada (3/3). Todos os testes do M12 passaram.

Planos (`EXPLAIN QUERY PLAN`, aparelho):

| Consulta | Plano |
|---|---|
| `PHOTO_FOLDER_DESC`, `PHOTO_UNFILED_DESC` | `SEARCH media_items USING INDEX index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)<(?,?))` |
| `PHOTO_FOLDER_ASC`, `PHOTO_UNFILED_ASC` | idem com `(sortDate,id)>(?,?)` |
| `COUNT_FOLDER`, `COUNT_UNFILED`, `UNFILE` | `SEARCH media_items USING COVERING INDEX index_media_items_folderId_sortDate_id (folderId=?)` |
| `FolderPageSql.AFTER` / `BEFORE` | `SEARCH f USING INDEX index_folders_nameKey (nameKey>?)` (ou `<`), `CORRELATED SCALAR SUBQUERY 1`, `SEARCH m USING COVERING INDEX index_media_items_folderId_sortDate_id (folderId=?)` |

Nenhuma varredura (`SCAN`) nem `TEMP B-TREE`.

Tempos (uma execução, só indicativos): 4 páginas de pastas (150 pastas,
~5 700 itens) em 35,1 / 6,9 / 7,1 / 5,4 ms (a primeira inclui o
aquecimento); mover 1 200 itens em 45,9 ms.

### Correções durante a validação

- Chave do `LazyColumn` = ID da pasta aparecia no `Bundle` salvo:
  substituída por `OpaqueKeys`.
- "0 itens" saía como "0 item" (regra de plural pt-BR): string própria
  "Nenhum item"; exclusão de pasta vazia mostra "Pasta excluída.".
- `UNFILE` usa o índice coberto (o plano esperado no teste foi ajustado ao
  observado, que é melhor).

## Riscos e limitações

- O IME pode ignorar `IME_FLAG_NO_PERSONALIZED_LEARNING` e o pedido de
  não corrigir (D5).
- A contagem por linha é uma subconsulta por pasta da página (40 por
  página); custo proporcional ao número de itens da pasta via índice
  coberto, sem varredura de tabela.
- Sem "selecionar tudo" (D3); mover milhares de itens exige selecionar um
  a um.
- Nomes de pasta são metadados privados dentro do banco cifrado; ficam
  visíveis na tela (com `FLAG_SECURE`).
- A ordem "por nome" é a ordem binária de `nameKey` (minúsculas Unicode,
  sem collation de idioma): um nome que começa com letra acentuada
  ("Álbum") vem depois de "zeta". Mudar isso exige outra chave e migração.
- Importar direto para a pasta aberta não existe (fora do escopo).

## Referências

- ADR 0006 (navegação e portão), ADR 0007 (banco e modelo), ADR 0014
  (galeria e paginação), ADR 0015 (visualizador), ADR 0016 (player).
- Spec, seções 4 (RF de pastas), 9.3 e 10 (M12).
