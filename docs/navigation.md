# Navegação e design system (M1)

## Estrutura

```
MainActivity
└── VaultApp (app/VaultApp.kt) — portão de bloqueio (ADR 0006)
    ├── LOCKED   → LockRoute (feature/lock)
    └── UNLOCKED → VaultNavHost (app/navigation)
                   NavigationSuiteScaffold + NavDisplay (Navigation 3)
```

Estado: `VaultSessionViewModel` (escopo da activity) com `LockState` e
`VaultNavigator` (pilha em `StateFlow<List<VaultRoute>>`).

## Rotas

| Rota | Tela | Destino de topo | Observação |
|---|---|---|---|
| (portão) | `LockRoute` / `LockScreen` | — | Não é rota; composta só quando bloqueado |
| `VaultRoute.Gallery` | `GalleryRoute` / `GalleryScreen` | Galeria (raiz) | "Todas as mídias"; ação de bloquear na barra superior |
| `VaultRoute.Folders` | `FoldersRoute` / `FoldersScreen` | Pastas | Placeholder (M2/M12) |
| `VaultRoute.Settings` | `SettingsRoute` / `SettingsScreen` | Configurações | Só "Bloquear agora" funciona (M4/M14) |

Política de pilha (`VaultNavigator`):
- A galeria é sempre a raiz. Selecionar outra aba resulta em `[Gallery, aba]`;
  selecionar a galeria resulta em `[Gallery]`.
- Voltar numa aba retorna à galeria; voltar na galeria fica com o sistema
  (sai do app).
- Bloquear/desbloquear redefine para `[Gallery]`.
- Rotas futuras (visualizador, player, pasta aberta, importação) entram como
  novos `VaultRoute` empilhados acima do destino de topo; o destino de topo
  ativo é o último da pilha que seja de topo (`currentTopLevelOf`).

## Layout adaptativo

- `NavigationSuiteScaffold` escolhe o componente pelo `WindowSizeClass`
  (`currentWindowAdaptiveInfoV2`): barra inferior em largura compacta e em
  altura compacta (celular em paisagem), rail em janelas médias/expandidas com
  altura suficiente (tablet, desdobrável).
- `LockScreen`: coluna em retrato; cabeçalho e teclado lado a lado quando a
  altura é compacta, com teclas de 56 dp.
- Conteúdo de coluna única (estados, lista de configurações) limitado a
  `VaultSpacing.contentMaxWidth` (480 dp).

## Design system (`core/designsystem`)

| Item | Arquivo | Uso |
|---|---|---|
| `VaultTheme` | `theme/Theme.kt` | Tema Material 3 escuro fixo (sem cor dinâmica) + `VaultTheme.spacing` |
| `VaultDarkColorScheme` | `theme/Color.kt` | Paleta |
| `VaultSpacing` | `theme/Theme.kt` | Escala 4/8/16/24/32 dp e largura máxima de conteúdo |
| `VaultIcons` | `component/VaultIcons.kt` | Material Symbols (Apache 2.0) como vector drawables; variantes `*Filled` para item selecionado |
| `VaultTopBar`, `VaultTopBarAction` | `component/VaultTopBar.kt` | Barra superior; ação só-ícone com descrição obrigatória |
| `EmptyState` | `component/StatusStates.kt` | Ícone, título, mensagem e ação opcional |
| `LoadingState` | `component/StatusStates.kt` | Progresso indeterminado com descrição acessível |
| `ErrorState` | `component/StatusStates.kt` | Erro genérico recuperável (sem detalhes internos) + "Tentar novamente"; live region |
| `PinDots` | `component/PinInput.kt` | Indica quantos dígitos foram digitados, nunca quais |
| `PinPad` | `component/PinInput.kt` | Teclado numérico sem estado (0–9 e apagar), teclas ≥ 56 dp |

Test tags públicas: `StatusStateTags`, `PinInputTags`, `LockScreenTags`,
`SettingsTags`, `VaultNavTags`.

Strings de UI: `res/values/strings.xml` (pt-BR).
