# ADR 0018 — Exclusão de itens do Vault e manutenção

**Status:** Aceita (M13, 2026-12-22). O usuário aprovou D1–D5, todas na
opção A, em 2026-12-22, antes de qualquer código, conforme `CLAUDE.md`,
seção "Antes de qualquer alteração", item 4. As "Escolhas de
implementação" derivam dessas decisões e dos detalhes fixos do pedido do
M13; não mudam nenhuma decisão aprovada.

## Contexto e escopo

O M12 terminou em `44b89e4`. `MediaRepository.remove(id)` (M2) apagava só
a linha, sem UI; os objetos cifrados ficavam para a manutenção de órfãos
(ADR 0010, D3), que roda uma vez por processo depois do primeiro
desbloqueio. O M13 (spec, seção 10; RF-10) entrega a exclusão permanente de
uma mídia ou de uma seleção, com confirmação, remoção da linha, do conteúdo
cifrado e da miniatura, e mensagens de erro de armazenamento.

Fora do escopo: lixeira, "selecionar tudo", excluir uma pasta junto com as
mídias, tela nova de armazenamento (informações de armazenamento são do
M14). Esquema v2 e formato cifrado v1 preservados; nenhuma migração.

## D1 — Ordem banco → arquivos

**A — Escolhida.** Uma transação apaga as linhas em lotes de 500 IDs e
devolve os nomes físicos lidos na mesma transação. Depois do commit, os
arquivos de conteúdo (`objects/`) e de miniatura (`thumbs/`) são apagados
com `VaultObjectStore.delete`, em `NonCancellable`. Uma falha ao apagar
fica para a manutenção de órfãos. Nunca existe linha apontando para objeto
ausente.

Rejeitadas: (B) arquivos antes das linhas (uma falha no meio deixaria
linhas sem objeto) e (C) tabela `pending_deletions` (esquema v3 e
migração).

**Limite aceito.** Um crash (processo morto) entre o commit e o apagamento
deixa os arquivos sem linha. Com outras linhas na tabela, a manutenção do
processo seguinte os apaga. Se a tabela ficar vazia (a exclusão apagou o
último item), a D4 do ADR 0010 mantém os objetos sem registro, como
proteção contra banco recriado: o resíduo cifrado fica até existir um
registro, e a primeira importação libera a exclusão na passada do processo
seguinte. O resíduo continua cifrado e só decifra com o keyset do Vault.

## D2 — Exclusão permanente e confirmação

**A — Escolhida.** Sem lixeira. Diálogo de confirmação com
`SecureFlagPolicy.SecureOn` e a contagem no título ("Excluir esta mídia?"
ou "Excluir N mídias?"). O texto diz que não é possível desfazer e que o
armazenamento flash do aparelho não garante o apagamento físico dos dados
(spec 2.2 e RF-10). `File.delete` sem sobrescrita, como no ADR 0010.

## D3 — Onde excluir

**A — Escolhida.**

- Barra de seleção de "Todas as mídias", da pasta aberta e de "Sem pasta":
  "Excluir" ao lado de "Mover"; a seleção é limpa depois de excluir.
- Visualizador: depois de excluir, mostra a próxima foto do escopo, senão a
  anterior, senão fecha.
- Player: libera o player e volta.
- Itens `ERROR` podem ser selecionados e excluídos (já eram selecionáveis
  pelo toque longo desde o M12).
- Continuam fora: selecionar tudo e excluir pasta junto com as mídias.

## D4 — Execução, bloqueio e importação

**A — Escolhida.** Mesmo padrão do "Mover" do M12: uma transação para toda
a seleção, em `Dispatchers.IO`, no escopo do ViewModel. O bloqueio não
cancela o apagamento de arquivos cujas linhas já foram confirmadas. O
bloqueio descarta o diálogo e a seleção. Um `MediaDeleter` em `data/media`
recusa a exclusão enquanto o importador não estiver ocioso; isso protege a
oferta de excluir o original de uma duplicata (ADR 0012, D6), que depende
da cópia existente no Vault.

## D5 — Resultado e manutenção

**A — Escolhida.** Snackbar com "N mídias excluídas.". Se algum arquivo
não puder ser apagado: "N mídias excluídas; alguns arquivos serão removidos
depois.", e a manutenção de órfãos volta a rodar no próximo desbloqueio
(`UnlockMaintenance.requestPass()`). Falha no banco: "Não foi possível
excluir. Nada foi alterado." As entradas dos itens excluídos saem do cache
de memória do `VaultImageLoader`. Nenhuma tela nova.

## Escolhas de implementação

### Domínio e dados

- `MediaRepository.delete(ids): List<DeletedMedia>` substitui
  `remove(id)`. `RoomMediaRepository.delete` abre uma transação de escrita
  e, por lote de 500 IDs distintos, lê `id, objectName, thumbnailName`
  (`MediaItemDao.deletionRows`) e apaga (`MediaItemDao.deleteIds`). Ler e
  apagar na mesma transação garante que uma miniatura trocada pelo reparo
  (ADR 0013, D6) logo antes seja a devolvida. IDs desconhecidos são
  ignorados. A FK `import_operations.mediaItemId … ON DELETE SET NULL`
  anula a referência (conferido no aparelho).
- `MediaFiles` (porta do domínio): `deleteContent` e `deleteThumbnail`
  devolvem `true` quando o arquivo não existe mais; falha é `false`, nunca
  exceção. `StoreMediaFiles` (dados) chama `VaultObjectStore.delete` e
  converte qualquer exceção em `false`, sem caminho em mensagem.
- `DeleteMediaUseCase` substitui `RemoveMediaItemUseCase`: confere o
  cancelamento antes de começar e depois roda transação e apagamentos
  juntos em `NonCancellable`. Motivo: um cancelamento que chegasse entre o
  commit e o retorno da transação perderia os nomes a apagar. Um bloqueio
  durante a transação fecha o banco em segundo plano: ou a transação
  termina antes e os arquivos são apagados, ou ela falha, o SQLite a desfaz
  e o resultado é falha sem arquivo apagado. Nos dois casos não sobra linha
  sem objeto. Qual dos dois acontece depende do momento do fechamento; não
  foi provocado em teste.
- `MediaDeleter` (escopo de aplicação, `AppContainer.mediaDeleter`):
  1. pede ao importador uma trava "ocioso" (`ImportIdleGate.holdIdle`);
     sem ela, devolve `ImportBusy`;
  2. roda o caso de uso (em `NonCancellable` a partir daqui);
  3. despeja as miniaturas dos IDs excluídos do cache de memória
     (`VaultImageLoader.evict`);
  4. se algum arquivo ficou, chama `onFilesPending`
     (`storageMaintenance::requestPass`);
  5. solta a trava.
  Resultado: `Deleted(count, filesPending)`, `ImportBusy` ou `Failed`, sem
  IDs nem nomes.
- **Trava do importador.** `MediaImporter.holdIdle()` só concede a trava
  com o estado `Idle` e sem oferta aberta (um resultado ainda exibido pode
  carregar a oferta de excluir o original). Enquanto houver uma trava,
  `start` devolve `BUSY`. Verificação e concessão acontecem sob o mesmo
  lock do importador, então uma importação não começa no meio de uma
  exclusão, e uma exclusão não começa com uma importação em andamento.
- **Re-armamento da manutenção.** `UnlockMaintenance.requestPass()` volta
  `isDone` para `false` e incrementa um contador de pedidos. Uma passada
  que estava rodando quando o pedido chegou não o consome (ela pode ter
  listado os diretórios antes): só marca `isDone` se o contador não mudou.
  O pedido vale a partir do próximo desbloqueio, como a passada normal.
- **Despejo do cache.** As chaves do Coil são
  `thumbnail:<geração>:<id>:<nome>`; `ThumbnailKeyer.itemIdOf` extrai o ID
  e `evict` remove toda entrada desse item, qualquer que seja o tamanho
  pedido (extras da chave).
- **Exclusão durante a manutenção.** O reconciliador só apaga nomes sem
  referência, e a exclusão só apaga arquivos depois que as linhas sumiram:
  os dois podem apagar o mesmo arquivo, e o segundo encontra o arquivo
  ausente. Linhas que a passada leu antes da exclusão e cujo conteúdo some
  depois viram um `UPDATE … status = 'ERROR'` sem efeito (a linha não
  existe mais). Coberto pelos testes instrumentados nas duas ordens.

### UI

- `MediaDeletion` (state holder sem Android, no estilo do `FolderMover`):
  `pending` (IDs da confirmação, só em memória), `busy`, `outcome`;
  `request`, `dismiss`, `confirm`, `consumeOutcome`, `reset`. Cada mudança
  de sessão chama `reset()` (fecha a confirmação, descarta o resultado e
  cancela o acompanhamento; o `MediaDeleter` termina o que começou). Um
  resultado que chega depois do bloqueio é descartado.
- `GalleryViewModel.deletion` cobre "Todas as mídias", a pasta e "Sem
  pasta" e limpa a seleção depois de excluir; falha e recusa mantêm a
  seleção. `DeleteMediaViewModel` serve o visualizador e o player.
- `DeleteMediaDialog`: `AlertDialog` com `SecureOn`; a contagem vem do
  tamanho da seleção. `DeleteMediaHost` mostra a confirmação e, nas
  grades, o resultado.
- Visualizador: `ViewerViewModel.showAfterDeletion()` relê os vizinhos a
  partir do cursor da foto excluída (a consulta keyset não precisa da
  linha), no escopo e na ordem do visualizador, e escolhe a próxima, senão
  a anterior (`PhotoNeighbors.afterDeletion`). Se a consulta falhar, usa os
  vizinhos já lidos, que são os da foto excluída. Sem foto, a rota fecha.
- Player: o toque em "Excluir" pausa; depois de excluir, `close()` libera o
  player e a rota volta.
- **Mensagem de rota que fecha.** A snackbar do visualizador ou do player
  sumiria com a rota. `DeletionNotices` (escopo de aplicação, limpo a cada
  bloqueio) recebe a mensagem, e a grade da galeria ou da pasta a mostra
  (`DeletionNoticesHost`). Só tipos e contagens, sem IDs.
- Importação em andamento: "Conclua a importação em andamento antes de
  excluir.". Itens que já não existiam: "Nenhuma mídia excluída. Os itens
  já não existiam.".
- Nada é registrado em log; os `toString` de `DeletedMedia`,
  `DeleteMediaResult` e `DeletionOutcome` omitem IDs e nomes.

## Validação

Testes JVM (fakes em memória):

- `MediaUseCasesTest`: linhas e depois os dois arquivos; arquivos apagados
  só com as linhas já ausentes; falha no banco não apaga nada; falha ao
  apagar um arquivo é informada e os outros continuam; item sem
  miniatura; 1 200 IDs numa chamada; seleção vazia; cancelamento durante o
  apagamento termina todos os arquivos; cancelamento antes do início não
  apaga nada.
- `MediaDeleterTest`: ordem banco → arquivos; falha ao apagar re-arma a
  manutenção; falha no banco não muda nada; recusa com importação ativa;
  trava mantida durante os apagamentos e solta depois; 1 200 itens;
  cancelamento depois do início termina despejo e re-armamento.
- `UnlockMaintenanceTest`: pedido roda de novo no próximo desbloqueio e só
  uma vez; pedido durante uma passada não é consumido por ela.
- `MediaImporterTest`: a trava torna `start` `BUSY` até ser solta; trava
  recusada com importação em andamento e com o resultado aberto.
- `MediaDeletionTest`: confirmar exclui todos os IDs numa chamada,
  inclusive item `ERROR`; cancelar não exclui; arquivos pendentes; falha
  no banco; recusa; bloqueio descarta confirmação e resultado; galeria
  limpa a seleção depois de excluir e mantém em falha; bloqueio descarta
  confirmação e seleção.
- `ViewerDeletionTest`: próxima, senão anterior, senão nenhuma; vizinhos
  relidos do cursor da foto excluída no escopo; falha da consulta usa os
  vizinhos já lidos; visualizador fechado não navega.

Instrumentados (moto g86 5G, Android 17, SQLCipher real):

- `MediaDeletionIntegrationTest`: linhas removidas,
  `import_operations.mediaItemId` anulado, invalidação pelo tracker de
  `media_items`, só os arquivos dos itens excluídos saem de `objects/` e
  `thumbs/`; 1 200 IDs numa transação, e um `RAISE(ABORT)` por gatilho
  temporário no item 1 100 (terceiro lote) desfaz tudo sem apagar arquivo;
  falha ao apagar (diretório não vazio no lugar da miniatura) mantém a
  linha apagada, pede nova manutenção, e a passada seguinte remove o
  resíduo; exclusão depois que a manutenção listou os diretórios e
  exclusão enquanto ela confere as linhas, sem linha marcada `ERROR` e sem
  arquivo de outro item apagado.
- `DeleteFlowTest` (Vault real, JPEGs e MP4 cifrados): seleção com item
  `ERROR` → confirmação com contagem, avisos e janela com `FLAG_SECURE` →
  cancelar mantém tudo → confirmar remove linhas e arquivos e limpa a
  seleção; exclusão dentro de uma pasta atualiza "Viagem (1)";
  visualizador mostra a próxima, depois a anterior, depois fecha com a
  mensagem na grade; player libera o player (`activePlayers == 0`), volta
  e apaga o arquivo; bloqueio com a confirmação aberta descarta confirmação
  e seleção sem excluir.

### Resultados em 2026-12-22

`./gradlew spotlessCheck check assembleRelease`: sucesso; 528 testes JVM,
0 falhas. Manifesto mesclado de release: só `USE_BIOMETRIC` e a permissão
interna `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (nenhuma dependência
nova).

`./gradlew connectedDebugAndroidTest`: 157 testes, 153 passaram, 4
ignorados (medições opt-in), 0 falhas.

### Correção durante a validação

- O teste de UI procurava o ícone de erro da célula na árvore mesclada; a
  célula mescla os descendentes, então a busca passou a usar a árvore não
  mesclada, como o `GalleryGridTest`.

## Riscos e limitações

- Sem apagamento físico garantido em memória flash (D2, spec 2.2): o
  arquivo cifrado é desvinculado, não sobrescrito.
- Crash entre o commit e o apagamento com a tabela vazia deixa resíduo
  cifrado até existir um registro (D1, ADR 0010 D4).
- Arquivos que falharam ao apagar ficam até a próxima passada da
  manutenção, no próximo desbloqueio; se o processo morrer antes, a passada
  normal do processo seguinte os encontra (sem a salvaguarda da tabela
  vazia, como acima).
- A exclusão de milhares de itens exige selecioná-los um a um (sem
  "selecionar tudo", D3).
- Uma importação escolhida no picker durante uma exclusão recebe `BUSY` e é
  ignorada em silêncio, como já acontecia com uma segunda importação; a
  janela é a duração da transação e dos apagamentos.
- A barra do visualizador tem quatro botões de texto; com fonte muito
  ampliada, eles podem não caber numa linha.

## Referências

- ADR 0007 (banco e modelo), ADR 0010 (armazenamento e manutenção),
  ADR 0012 (exclusão do original), ADR 0013 (miniaturas), ADR 0014
  (galeria), ADR 0015 (visualizador), ADR 0016 (player), ADR 0017 (pastas).
- Spec, seções 2.2, 4 (RF-10) e 10 (M13).
