# Navegação e design system (M1, portão no M4, galeria no M9, visualizador no M10, player no M11, pastas no M12, configurações no M14)

## Estrutura

```
VaultApplication ── AppContainer ── VaultAccess / VaultSession (escopo de aplicação, ADR 0009)
MainActivity (FLAG_SECURE, overlays ocultos; onStop → AutoLock: bloqueia ou inicia o prazo; onStart verifica o prazo antes do primeiro frame — ADR 0019)
└── VaultApp (app/VaultApp.kt) — portão (ADR 0006, ADR 0009)
    ├── CHECKING       → vazio (detectando slot e banco)
    ├── FIRST_ACCESS   → SetupRoute (feature/setup)
    ├── LOCKED         → LockRoute (feature/lock)
    ├── UNLOCKED       → VaultNavHost (app/navigation)
    │                    NavigationSuiteScaffold + NavDisplay (Navigation 3)
    └── UNRECOVERABLE  → UnrecoverableScreen (feature/lock)
```

Estado: `VaultAccess.gateState` (escopo de aplicação), observado por
`VaultSessionViewModel` (escopo da activity), que também guarda o
`VaultNavigator` (pilha em `StateFlow<List<VaultRoute>>`).

## Portão (fora do grafo)

| Estado | Tela | Quando |
|---|---|---|
| `FIRST_ACCESS` | `SetupRoute` / `SetupScreen` | Sem slot de PIN e sem banco; também durante a oferta de biometria logo após a criação |
| `LOCKED` | `LockRoute` / `LockScreen` | Slot válido e sessão fechada |
| `UNLOCKED` | `VaultNavHost` | Sessão aberta (chaves + banco) |
| `UNRECOVERABLE` | `UnrecoverableScreen` | Slot corrompido, versão não suportada, `K_pin` ausente ou banco sem slot |

Primeiro acesso (`SetupStep`): `WARNING` (sem recuperação) → `CREATE_PIN` →
`CONFIRM_PIN` → `CREATING` (~3 s) → `OFFER_BIOMETRICS`/`ENROLLING` (só com
biometria forte disponível). "Voltar" recua um passo nos passos de PIN.

Tela de bloqueio: PIN, botão de digital quando o slot biométrico existe,
prompt automático a cada bloqueio, mensagens genéricas e contagem regressiva
do atraso. Se o bloqueio ocorreu durante uma troca de PIN, mostra o aviso
(em andamento, concluída ou não concluída) até o próximo desbloqueio
(M14, ADR 0019, D3). Nenhuma tela do portão usa `Dialog`/`Popup` (janelas separadas).

## Rotas

| Rota | Tela | Destino de topo | Observação |
|---|---|---|---|
| `VaultRoute.Gallery` | `GalleryRoute` / `GalleryScreen` | Galeria (raiz) | "Todas as mídias": grade paginada (M9, ADR 0014) com cabeçalho por mês, selo de vídeo e ícone de erro; fotos abrem o visualizador, vídeos abrem o player (M11). Toque longo entra em seleção múltipla com "Mover" (M12, ADR 0017) e "Excluir" (M13, ADR 0018). Barra superior: inverter a ordem e bloquear. FAB "Importar" abre o Photo Picker (M6, ADR 0011) e mostra os diálogos de importação (`feature/mediaimport`), com a prévia pela `VaultThumbnail` (M8, ADR 0013) |
| `VaultRoute.Viewer(initial, order, scope)` | `ViewerRoute` / `ViewerScreen` | Galeria ou Pastas | Foto em tela cheia, sem barra/rail. Pinça/pan, anterior/próxima somente entre fotos do escopo (todas, uma pasta ou "Sem pasta"), "Mover para pasta", "Excluir" (mostra a próxima foto do escopo, senão a anterior, senão fecha), fechar/bloquear, carregamento/erro/nova tentativa (M10, ADR 0015; M12, ADR 0017; M13, ADR 0018) |
| `VaultRoute.Player(video)` | `PlayerRoute` / `PlayerScreen` | Galeria | Um vídeo, sem barra/rail e sem anterior/próxima. Superfície, fechar/bloquear, reproduzir/pausar, seek com posição/duração, silenciar, tela cheia (abre em tela cheia; controles somem 2 s após o último toque durante a reprodução; toque no centro pausa e mostra controles e barras; fora do centro alterna os controles; reproduzir volta à tela cheia); carregando, "formato não suportado" e "não foi possível ler" (com nova tentativa); "Mover para pasta"; "Excluir" (pausa, confirma, libera o player e volta) (M11, ADR 0016; M12, ADR 0017; M13, ADR 0018) |
| `VaultRoute.Folders` | `FoldersRoute` / `FoldersScreen` | Pastas | "Sem pasta" fixa e pastas por nome com contagem, paginadas; FAB "Nova pasta"; renomear/excluir no menu da linha (M12, ADR 0017) |
| `VaultRoute.FolderContent(scope, token)` | `FolderContentRoute` / `GalleryScreen` | Pastas | Grade de uma pasta ou de "Sem pasta": escopo próprio, ordem global, título "nome (N)", voltar, renomear/excluir na barra (só pasta), seleção múltipla; sem importar. Fecha sozinha se a pasta deixa de existir (M12, ADR 0017) |
| `VaultRoute.Settings` | `SettingsRoute` / `SettingsScreen` | Configurações | Segurança: "Bloquear agora", bloqueio automático (diálogo com Imediatamente/30 s/1 min/5 min), "Alterar PIN" (PIN atual → novo → confirmação → progresso, numa tela de PIN dentro da rota) e toggle de biometria (ativar pede PIN atual + digital). Armazenamento: fotos, vídeos, espaço do Vault e espaço livre. Sobre: versão, aviso de perda permanente, limites e "Licenças" (M14, ADR 0019) |
| `VaultRoute.Licenses` | `LicensesRoute` / `LicensesScreen` | Configurações | Componentes de terceiros, Apache 2.0 e licença do SQLCipher, lidos de `res/raw` em IO; voltar retorna a Configurações (M14, ADR 0019, D4) |

Política de pilha (`VaultNavigator`):
- A galeria é sempre a raiz. Selecionar outra aba resulta em `[Gallery, aba]`;
  selecionar a galeria resulta em `[Gallery]`.
- Voltar numa aba retorna à galeria; voltar na galeria fica com o sistema
  (sai do app).
- Cada evento de bloqueio (botão, `onStop` com "Imediatamente" ou tela apagada, prazo vencido, tela apagada durante o prazo) redefine para `[Gallery]`. Dentro do prazo, a pilha é mantida (ADR 0019, D1).
- Licenças entram só acima de Configurações (`openLicenses`); a barra continua com Configurações selecionada.
- A importação de uma mídia (M6) não é rota: o Photo Picker é uma activity do
  sistema e o progresso/resultado são diálogos sobre a galeria
  (`ImportProgressDialog`, `ImportResultDialog`), com `FLAG_SECURE` próprio
  (`SecureFlagPolicy.SecureOn`), porque `Dialog` é uma janela separada.
- O visualizador entra acima da galeria (`openPhoto`), com foto inicial e
  ordem capturada no toque. Um segundo pedido enquanto já aberto não
  duplica a entrada. Fechar/voltar cancela o trabalho antes da animação de
  saída; bloquear descarta a rota. `clazzContentKey = { "viewer" }` evita
  colocar o ID em chaves do estado salvável do Navigation 3.
- O player entra acima da galeria (`openVideo`) com só o ID do vídeo, em
  memória (`VideoRef`, `toString` sem dados). Com o visualizador ou o
  player aberto, novos pedidos de foto/vídeo são ignorados
  (`isFullScreen`). Fechar/voltar libera o player antes da animação;
  bloquear descarta a rota. `clazzContentKey = { "player" }`.
- A pasta aberta entra acima de Pastas (`openFolder(scope)`), só quando o
  topo é `Folders` e o escopo não é "todas"; `closeFolder()` só desempilha
  `FolderContent`. `clazzContentKey = { "folder" }`; cada abertura recebe
  um `token` em memória e o ViewModel usa `key = "folder-$token"`, para
  não reaproveitar o da pasta anterior. Fotos abertas dela levam o escopo
  (`openPhoto(ref, order, scope)`); vídeos abrem o player normalmente.
- O destino de topo ativo é o último da pilha que seja de topo
  (`currentTopLevelOf`).

## Galeria (M9, ADR 0014)

```
GalleryRoute
├── GalleryViewModel (Factory: AppContainer.mediaLibrary + galleryOrder)
│   └── entries: Flow<PagingData<GalleryEntry>>  — Pager novo por estado da sessão e por ordem
└── GalleryScreen
    ├── VaultTopBar: inverter ordem (GalleryTags.ORDER), bloquear
    ├── itens > 0        → LazyVerticalGrid (GalleryTags.GRID), GridCells.Adaptive(96 dp)
    │   ├── GalleryEntry.MonthHeader → texto de largura total, título (GalleryTags.MONTH_HEADER)
    │   ├── GalleryEntry.Media       → célula quadrada (GalleryTags.media(id)): VaultThumbnail,
    │   │                              ou ícone de erro se ERROR (GalleryTags.BROKEN);
    │   │                              vídeo com selo play + duração (GalleryTags.VIDEO_BADGE)
    │   └── rodapé de append: indicador (APPEND_LOADING) ou "Tentar novamente" (APPEND_ERROR)
    ├── refresh com erro → ErrorState com "Tentar novamente"
    ├── fim sem itens    → EmptyState "Nenhuma mídia"
    └── senão            → LoadingState
```

- Chaves dos itens: `"<ordem>:<id>"` e `"<ordem>:month:<aaaa-mm>"`. Ao
  inverter a ordem, a grade recebe um estado de rolagem novo e começa do
  topo.
- A ordem (`GalleryOrderStore`) tem escopo de aplicação: sobrevive a
  bloqueios e a trocas de aba.
- Descrição de cada célula: tipo, duração (vídeo) e data/hora completas; o
  selo não é lido separadamente.

## Pastas (M12, ADR 0017)

```
FoldersRoute
├── FoldersViewModel: folders (Pager por sessão, FolderPagingSource), unfiledCount,
│                     editor (FolderEditor), keys (OpaqueKeys)
└── FoldersScreen (FoldersTags.LIST)
    ├── VaultTopBar: bloquear;  FAB (CREATE) → FolderNameDialog
    ├── "Sem pasta" (UNFILED) → openFolder(MediaScope.Unfiled)
    ├── pastas (folder(id)): ícone, nome, contagem; menu (menu(id)) → RENAME | DELETE
    └── rodapé: LOAD_ERROR | carregando | EMPTY_HINT

FolderContentRoute (viewModel key "folder-$token")
├── GalleryViewModel(scope): grade, ScopeHeader (pasta, contagem, gone), seleção, mover, editor
└── GalleryScreen: título "nome (N)", BACK, MENU → renomear/excluir, sem FAB

Seleção (GalleryScreen, em qualquer escopo)
├── toque longo → startSelection; toque → toggle; voltar/fechar → clearSelection
└── SelectionTopBar: SELECTION_CANCEL, SELECTION_TITLE ("N selecionados"), SELECTION_MOVE,
                     SELECTION_DELETE (M13)

MoveToFolderHost(FolderMover)   — galeria, pasta, visualizador (MoveToFolderViewModel), player
└── ModalBottomSheet SecureOn (MoveSheetTags.SHEET): UNFILED, folder(id), NEW_FOLDER → diálogo → cria e move
```

- Excluir: `FolderDeleteDialog` com a contagem; transação `UPDATE
  media_items SET folderId = NULL` + `DELETE`. Por dentro, o cabeçalho vira
  `gone` e a rota fecha.
- Diálogos (`FolderDialogTags`), folha e menu das linhas são janelas
  separadas com `SecureFlagPolicy.SecureOn`. O texto digitado fica no
  `FolderEditor` (ViewModel); o campo pede
  `IME_FLAG_NO_PERSONALIZED_LEARNING` (`InterceptPlatformTextInput`) e
  desliga a correção automática.
- Chaves da lista e da folha: `OpaqueKeys` (números em memória), porque a
  chave de um item de lazy layout pode ir para o estado salvo.
- Cada mudança de sessão limpa seleção, folha, diálogos e mensagens.

## Exclusão de itens (M13, ADR 0018)

```
GalleryViewModel.deletion / DeleteMediaViewModel.deletion (visualizador, player)
└── MediaDeletion: pending (IDs da confirmação), busy, outcome; reset() a cada mudança de sessão
    └── AppContainer.mediaDeleter (MediaDeleter): trava do importador → DeleteMediaUseCase
        (linhas numa transação, depois arquivos) → despejo do cache de miniaturas
        → UnlockMaintenance.requestPass() se algum arquivo ficou

DeleteMediaHost(MediaDeletion)
├── DeleteMediaDialog SecureOn (DeleteMediaTags.DIALOG, CONFIRM, CANCEL)
└── snackbar do resultado (grades); visualizador e player tratam o resultado na rota
DeletionNoticesHost(AppContainer.deletionNotices) — grade da galeria e da pasta
```

- Galeria, pasta e "Sem pasta": `SELECTION_DELETE` na barra de seleção;
  a seleção é limpa depois de excluir e mantida em falha ou recusa.
- Visualizador (`ViewerTags.DELETE`): depois de excluir,
  `ViewerViewModel.showAfterDeletion()` relê os vizinhos a partir do
  cursor da foto excluída; sem foto, a rota fecha e a mensagem vai para
  `DeletionNotices`.
- Player (`PlayerTags.DELETE`): pausa ao abrir a confirmação; depois de
  excluir, libera o player, fecha a rota e deixa a mensagem em
  `DeletionNotices`.
- O bloqueio descarta a confirmação, a seleção e as mensagens; arquivos de
  linhas já confirmadas continuam sendo apagados.

## Player (M11, ADR 0016)

```
PlayerRoute
├── PlayerViewModel (Factory: AppContainer.videos) — dono do ExoPlayer da entrada
├── MediaVolumeKeys  — volumeControlStream = STREAM_MUSIC enquanto na tela
├── SystemBars       — tela cheia esconde/mostra as barras do sistema
├── PlayerChrome     — tela cheia + sobreposição visível (salvável, dois booleanos);
│                      ocultação automática em 2 s, PlayerTapZone (zona central)
└── PlayerScreen (PlayerTags.SCREEN)
    ├── VideoFrame (PlayerTags.SURFACE): PlayerSurface ajustada + cortina até o 1º quadro;
    │                                    keepScreenOn só enquanto isPlaying
    ├── topo: fechar (CLOSE), bloquear (LOCK) — some com os controles em tela cheia
    ├── centro: LoadingState | BUFFERING | UNSUPPORTED (EmptyState) | UNREADABLE (ErrorState)
    └── PlayerControls: POSITION, SEEK (Slider), DURATION, PLAY_PAUSE, MUTE, FULLSCREEN
                        (somem em tela cheia; toque fora do centro os mostra)
```

Os state holders do `media3-ui-compose` (play/pause, mudo, progresso,
apresentação) são observados por wrappers fixados em
`Dispatchers.Main.immediate` (`PlayerStates.kt`).

## Layout adaptativo

O visualizador e o player usam `NavigationSuiteType.None`. `ViewerViewModel`, com
escopo da entrada, guarda somente em memória a foto atual, os dois vizinhos
e o bitmap. Sobrevive à rotação; o encaixe é recalculado quando muda a
viewport. `ViewerRoute` espera um frame sem a imagem anterior antes de
iniciar outro decode. `PhotoViewer` vem do `AppContainer`; o mutex do
carregador serializa trabalho em IO, sem cache completo ou prefetch.

No encaixe, um swipe horizontal de pelo menos 64 dp e predominância
horizontal de 1,5× troca de foto ao terminar o gesto. Pinça ou um gesto
iniciado com zoom suprimem a navegação até o fim. Zoom entre 1× e 5×,
pan limitado à geometria da foto encaixada e foco da pinça preservado.
`ViewerTags` identifica tela, foto e botões; a foto tem descrição e estado
de zoom, com ações acessíveis para ampliar e restaurar encaixe.

- `NavigationSuiteScaffold` escolhe o componente pelo `WindowSizeClass`
  (`currentWindowAdaptiveInfoV2`): barra inferior em largura compacta e em
  altura compacta (celular em paisagem), rail em janelas médias/expandidas com
  altura suficiente (tablet, desdobrável).
- `PinEntryLayout` (bloqueio, primeiro acesso, PIN em Configurações): coluna
  em retrato; cabeçalho e teclado lado a lado quando a altura é compacta, com
  teclas de 56 dp.
- Conteúdo de coluna única (estados, lista de configurações) limitado a
  `VaultSpacing.contentMaxWidth` (480 dp).

## Design system (`core/designsystem`)

| Item | Arquivo | Uso |
|---|---|---|
| `VaultTheme` | `theme/Theme.kt` | Tema Material 3 escuro fixo (sem cor dinâmica) + `VaultTheme.spacing` |
| `VaultDarkColorScheme` | `theme/Color.kt` | Paleta |
| `VaultSpacing` | `theme/Theme.kt` | Escala 4/8/16/24/32 dp e largura máxima de conteúdo |
| `VaultIcons` | `component/VaultIcons.kt` | Material Symbols (Apache 2.0) como vector drawables; variantes `*Filled` para item selecionado |
| `VaultTopBar`, `VaultTopBarAction` | `component/VaultTopBar.kt` | Barra superior (título em uma linha com reticências, ícone de navegação opcional); ação só-ícone com descrição obrigatória |
| `EmptyState` | `component/StatusStates.kt` | Ícone, título, mensagem e ação opcional |
| `LoadingState` | `component/StatusStates.kt` | Progresso indeterminado com descrição acessível |
| `ErrorState` | `component/StatusStates.kt` | Erro genérico recuperável (sem detalhes internos) + "Tentar novamente"; live region |
| `PinDots` | `component/PinInput.kt` | Indica quantos dígitos foram digitados, nunca quais |
| `PinPad` | `component/PinInput.kt` | Teclado numérico sem estado (0–9 e apagar), teclas ≥ 56 dp |
| `PinEntryLayout`, `PinEntryStatusText` | `component/PinEntryLayout.kt` | Tela de PIN completa: ícone, título, pontos, linha de status, teclado e ações |
| `VaultThumbnail` | `component/VaultThumbnail.kt` | Miniatura pelo `ImageLoader` do app (ADR 0013): placeholder neutro, ícone de erro na falha; recebe o carregador explicitamente; usada na prévia da importação e nas células da galeria |

Test tags públicas: `StatusStateTags`, `PinInputTags`, `PinEntryTags`,
`LockScreenTags`, `SetupTags`, `UnrecoverableTags`, `SettingsTags`,
`VaultNavTags`, `VaultAppTags`, `GalleryTags`, `VaultThumbnailTags`, `ViewerTags`,
`PlayerTags`, `FoldersTags`, `FolderContentTags`, `FolderDialogTags`,
`MoveSheetTags`, `DeleteMediaTags`.

Strings de UI: `res/values/strings.xml` (pt-BR).
