# ADR 0014 — Galeria unificada e paginação

**Status:** Aceita (M9, 2026-12-18). D1–D7 foram aprovadas antes da
implementação, todas na opção recomendada. As "Escolhas de implementação"
derivam delas e não mudam nenhuma decisão aprovada. A troca da forma da
consulta keyset (abaixo) estava prevista entre os riscos aprovados.

## Contexto

Até o M8 a galeria era um estado vazio fixo: os itens importados não
apareciam. O DAO já tinha consultas keyset por `(sortDate, id)` nos dois
sentidos e nos escopos todas / sem pasta / pasta (ADR 0007), e o
`VaultImageLoader` (ADR 0013) já carregava miniaturas cifradas por
`ThumbnailRef`. Faltavam: a fonte do Paging 3, a invalidação após
importação, movimentação, exclusão e reparo de miniatura, a grade, a ordem
e o comportamento no bloqueio.

Fatos verificados antes das decisões (Google Maven e bytecode, 2026-12-18):
`androidx.paging` 3.5.3 é a versão estável (3.6.0-alpha01 é alpha);
`paging-compose` 3.5.3 depende só de `paging-common` e do runtime do
Compose; `paging-runtime` traria RecyclerView e LiveData; `room3-paging`
3.0.3 existe e pagina por `LIMIT/OFFSET`; o Room 3.0.3 tem
`InvalidationTracker.createFlow(vararg tables, emitInitialState)`.

## D1 — Fonte própria por keyset

`MediaPagingSource` (`data/media`) sobre `MediaRepository.listPage`, sem
`room3-paging`. A chave é o cursor `(sortDate, id)` de um item carregado:

- **Append:** itens depois da chave.
- **Prepend:** itens antes da chave, pela consulta da ordem oposta, invertida.
- **Refresh com chave:** até metade da carga antes da chave e o restante a
  partir dela (a linha da chave entra se ainda existir); sem chave, do
  início. `getRefreshKey` devolve o cursor do item mais perto da âncora.

Nenhuma consulta usa offset: uma página custa o mesmo em qualquer
profundidade e uma inserção ou exclusão em outro ponto não desloca uma
página sobre linhas já mostradas.

A invalidação vem do `InvalidationTracker.createFlow("media_items",
emitInitialState = false)` do banco da sessão. Cada emissão chama
`InvalidatingPagingSourceFactory.invalidate()`.

### Forma da consulta (risco aprovado, verificado)

`EXPLAIN QUERY PLAN` no SQLCipher 4.22 (SQLite 3.55.0) do aparelho, com
10 000 linhas:

| Forma | Escopo todas | Escopo sem pasta |
|---|---|---|
| `sortDate < ? OR (sortDate = ? AND id < ?)` (até o M8) | `SCAN media_items USING INDEX index_media_items_sortDate_id` (percorre o índice desde o início) | `SEARCH … USING INDEX index_media_items_folderId_sortDate_id (folderId=?)` (só a pasta é faixa) |
| `(sortDate, id) < (?, ?)` (M9) | `SEARCH … USING INDEX index_media_items_sortDate_id ((sortDate,id)<(?,?))` | `SEARCH … (folderId=? AND (sortDate,id)<(?,?))` |

As seis consultas de página passaram para o row value. Elas ficam em
`MediaPageSql` (`core/database/dao`), que o `MediaItemDao` e o teste de
plano usam, de modo que o SQL conferido é o que roda. Sem migração: o
esquema e os índices não mudaram.

## D2 — Dependências

Só `androidx.paging:paging-common` e `paging-compose` 3.5.3 no app;
`paging-testing` 3.5.3 só em `testImplementation` e
`androidTestImplementation`. Nenhuma dependência transitiva nova no
`releaseRuntimeClasspath` (`paging-common-android` puxa `annotation`,
`core-common`, `kotlin-stdlib` e `coroutines-core`, já presentes; o
`paging-compose-android` usa o runtime/ui do Compose e o `lifecycle-runtime`
já existentes). O manifesto mesclado de release ficou idêntico ao do M8
(comparado por `diff`); a verificação de permissões continua passando.

## D3 — `PagingConfig`

`pageSize = 40`, `initialLoadSize = 40`, `prefetchDistance = 40`,
`enablePlaceholders = false`, `maxSize = 400`
(`GalleryViewModel.PAGING_CONFIG`).

Observado no aparelho: o refresh carrega 40; como toda a primeira tela
fica a menos de 40 itens do fim da lista, o Paging pede a segunda página em
seguida. A tela inicial passa a ter 80 itens e para aí até a grade rolar
(`GalleryGridTest`). Rolando até o fim de 2 000 itens, a lista nunca passou
de 400 itens carregados.

## D4 — Escopo do pager e sessão

- O `GalleryViewModel` monta um `Pager` novo a cada estado da sessão
  (cada bloqueio e cada desbloqueio, `SessionState(geração, desbloqueado)`)
  e a cada troca de ordem (`flatMapLatest`), seguido de `cachedIn`. Nenhum
  pager sobrevive à sessão de que leu, mesmo que a ViewModel sobreviva.
- Cada fonte pega o banco da sessão ao ser criada
  (`MediaLibrary.current()`). Com o Vault bloqueado não há banco: a fonte
  devolve `LoadResult.Error(GalleryLockedException)` sem consultar nada. Uma
  fonte cuja sessão foi bloqueada depois de criada também devolve esse erro
  antes de consultar (`LibraryAccess.isOpen`), e uma consulta que falha
  porque o bloqueio fechou o banco é relatada como bloqueio.
- Outras falhas viram `GalleryLoadException`, sem causa e sem mensagem
  interna; a tela mostra o erro genérico com "Tentar novamente".
- A UI recebe `GalleryMedia` (`domain/model`): id, tipo, `ThumbnailRef`,
  data de ordenação, duração e `isBroken` (status `ERROR`, ver abaixo). Sem
  `objectName`, MIME, tamanho ou pasta; `toString` sem identificadores.

## D5 — Ordem

`GalleryOrderStore` com escopo de aplicação (`AppContainer.galleryOrder`),
só em memória: sobrevive a bloqueios e a trocas de tela e se perde com o
processo. Padrão: mais recentes primeiro. Botão na barra superior
(`swap_vert`) com descrição da ação ("Mostrar mais antigas primeiro" /
"Mostrar mais recentes primeiro"). Persistência fica para o M14.
**M14 (ADR 0019, D2):** a ordem é gravada em `app_settings` a cada troca e
restaurada ao abrir a sessão (`GalleryOrderStore.restore`).

## D6 — Apresentação

- `LazyVerticalGrid` com `GridCells.Adaptive(96 dp)`, espaçamento de 2 dp e
  folga inferior para o FAB.
- Cabeçalho por mês ("dezembro de 2026") com `insertSeparators`
  (`TerminalSeparatorType.SOURCE_COMPLETE`), largura total
  (`GridItemSpan(maxLineSpan)`), semântica de título. O mês é calculado no
  fuso do aparelho.
- Chaves: `"<ordem>:<id>"` para mídia e `"<ordem>:month:<aaaa-mm>"` para
  cabeçalho; únicas e estáveis dentro de uma ordem.
- Vídeo: selo no canto inferior direito com ícone de play (Material Symbols
  `play_arrow`) e duração (`0:42`, `1:02:03`).
- Descrição acessível por célula, com tipo, duração e data/hora completas
  em pt-BR ("Vídeo, 0:42, 17 de dezembro de 2026 09:05"); o selo não é lido
  de novo.

## D7 — Toque

Sem ação no M9: as células não são clicáveis. Visualizador (M10) e player
(M11) entram como rotas novas.

## Escolhas de implementação

- **`MediaLibrary` / `SessionMediaLibrary`** (`data/media`): `current()`
  lê a geração, o banco e a geração de novo (um bloqueio entre as leituras
  devolve `null`) e entrega um `LibraryAccess(media, isOpen, changes)`.
  `sessionStates` combina `generations` e `isUnlocked` da sessão.
- **Invalidação por pager:** um `channelFlow` coleta `changes` do acesso
  obtido na criação do pager e repassa o `pager.flow`. Ao trocar a sessão
  ou a ordem, o `flatMapLatest` cancela os dois.
- **Troca de ordem:** a ordem entra na chave e a grade ganha um estado de
  rolagem novo por ordem (`key(order)`), então a lista invertida começa do
  topo em vez de procurar a chave do item visível.
- **Itens `ERROR`:** a célula mostra o ícone de erro sobre o fundo neutro e
  não pede a miniatura ao carregador: regenerar exigiria o conteúdo que
  falta. A descrição diz "Foto indisponível" / "Vídeo indisponível".
- **Estados:** carregando enquanto a lista está vazia e o refresh não
  terminou; vazio quando o refresh terminou sem itens e o fim foi alcançado;
  erro com "Tentar novamente" quando o refresh falhou sem itens. Falha de
  append mostra um rodapé com "Tentar novamente"; append em andamento, um
  indicador pequeno.
- **Formatação:** `GalleryFormat` (mês, data completa, duração) em pt-BR
  fixo, como todas as strings da UI.
- **Reparo de miniatura:** cada troca de `thumbnailName` (ADR 0013, D6)
  invalida a fonte e refaz o refresh em torno da âncora. Sem debounce: nada
  foi medido que o justifique (risco aprovado).

## API

| Tipo | Papel |
|---|---|
| `GalleryMedia`, `MediaItem.toGalleryMedia()` (`domain/model`) | modelo reduzido (D4) |
| `MediaLibrary`, `SessionMediaLibrary`, `LibraryAccess`, `SessionState` (`data/media`) | banco da sessão e invalidação (D1/D4) |
| `MediaPagingSource`, `GalleryLockedException`, `GalleryLoadException` (`data/media`) | D1/D4 |
| `MediaPageSql` (`core/database/dao`) | SQL das consultas de página |
| `GalleryViewModel`, `GalleryEntry`, `GalleryOrderStore`, `GalleryFormat` (`feature/gallery`) | D3–D6 |
| `GalleryScreen`, `GalleryTags` (`feature/gallery`) | grade, estados, selo |

`VaultIcons.PlayFilled` e `VaultIcons.SwapVertical` foram adicionados.
Esquema (v2) e formato cifrado (v1) não mudaram.

## Testes

- JVM: `MediaPagingSourceTest` com o `TestPager` do `paging-testing` e um
  repositório em memória com a mesma semântica de row value (zero itens, um
  item, mistura de tipos e item `ERROR` no modelo reduzido, carga inicial
  de 40 com uma consulta, append até o fim sem repetição, ordem mais antiga,
  refresh com chave carregando metade antes e prepend do restante, refresh
  perto do topo, refresh depois de inserir no topo/no meio/no fim, depois de
  excluir o próprio item âncora, depois de mover itens para fora do escopo
  sem pasta, chave de refresh perto da âncora, bloqueado sem acesso e com
  sessão bloqueada sem consultar, falha genérica sem causa, falha por
  bloqueio); `GalleryViewModelTest` com `asSnapshot` (cabeçalhos por mês e
  chaves únicas, mês no fuso do aparelho, troca de ordem com chaves
  próprias, ordem com escopo de aplicação, alteração confirmada refaz a
  lista, bloqueado sem leitura, pager novo por sessão sobre o banco novo,
  páginas seguintes só ao rolar e sem repetição); `GalleryFormatTest`.
- Instrumentados (ZF525JVG7R, SQLCipher real):
  `GalleryPagingDatabaseTest` com 10 000 linhas só de metadados (plano das
  seis consultas, tempo por página percorrendo tudo, topo e fundo
  alternados, refresh no fundo centrado na âncora, ordem mais antiga, e
  inserção/exclusão/movimentação/reparo de miniatura no meio da paginação,
  cada uma invalidando pelo tracker, com refresh na âncora e nenhum item
  repetido); `GalleryGridTest` com a sessão real, biblioteca sintética e um
  `ImageLoader` de teste (estado vazio, rolagem até o fim de 2 000 itens,
  descrições, selo, ícone de erro sem pedido ao carregador, cabeçalhos,
  troca de ordem); `GalleryImportFlowTest` com a `MainActivity` real (foto e
  vídeo importados aparecem na grade sem ação manual, com a miniatura
  cifrada carregada pelo `VaultImageLoader` e o selo no vídeo).

### Medição: tempo por página (conexão única, ADR 0007)

moto g86 5G, 2026-12-18, `GalleryPagingDatabaseTest`, 10 000 linhas, página
de 40 pelo `MediaPagingSource` (inclui o mapeamento para `GalleryMedia`).

| Execução | Páginas | Mediana | p95 | Máximo |
|---|---|---|---|---|
| suíte do M9 (aparelho no estado lento do ADR 0007) | 251 | 11,7 ms | 12,8 ms | 16,0 ms |
| isolada, 1ª | 251 | 2,4 ms | 2,9 ms | 7,4 ms |
| isolada, 2ª | 251 | 2,4 ms | 2,9 ms | 8,0 ms |

Topo e linha 9 000 alternados 25 vezes no mesmo estado: mediana 1,32 ms e
1,32 ms (1ª), 1,40 ms e 1,39 ms (2ª). A diferença entre as execuções vem do
estado do aparelho já descrito no ADR 0007, não da profundidade. Refresh na
linha 8 000 (duas consultas): 6,4 ms.

Rolagem da grade (`GalleryGridTest`): 2 000 itens até o fim em 25 passos,
11,9 s incluindo as esperas; no máximo 400 itens carregados; 812 células
pediram miniatura.

Decisão: a conexão única basta. O WAL continua desligado (ADR 0007).

### Teste manual (Photo Picker real)

Executado pelo usuário no moto g86 5G em 2026-12-18, com sucesso: fotos e um
vídeo importados pelo picker apareceram na grade sem sair da tela, com
cabeçalho do mês e selo com duração no vídeo; a ordem foi invertida e
restaurada; o app foi para segundo plano (bloqueio) e desbloqueado com a
grade e a ordem mantidas; a tela foi girada; tocar numa miniatura não fez
nada. Conferido depois por `adb`: o logcat do processo não teve nomes
físicos, caminhos, URIs nem exceções; `objects/` e `thumbs/` com 4 arquivos
cada, `tmp/`, `cache/` e `code_cache/` vazios.

## Consequências

- O M10/M11 tornam a célula clicável e abrem rotas novas a partir do item.
- O M12 reaproveita a fonte com `MediaScope.InFolder`/`Unfiled` (as
  consultas já são faixa de índice) e acrescenta contagens.
- O M13 tem a invalidação pronta: excluir um item refaz a lista.
- A ordem voltava ao padrão quando o processo morria; desde o M14 ela fica
  no banco cifrado (ADR 0019).
