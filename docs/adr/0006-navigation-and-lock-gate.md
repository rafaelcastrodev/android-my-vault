# ADR 0006 — Navegação e portão de bloqueio

**Status:** Aceita (M1, 2026-12-17)

## Contexto

M1 pede navegação entre bloqueio, galeria, pastas e configurações. A spec cita
"AndroidX Navigation conforme necessário" sem fixar a biblioteca. O bloqueio
(M4) precisa garantir que conteúdo do Vault não fique acessível por "voltar",
não permaneça composto por baixo da tela de bloqueio e não sobreviva em estado
salvo.

## Opções

**Biblioteca**
- **Navigation 3 1.2.2 (escolhida):** a pilha é uma lista de estado do próprio
  app; limpar a pilha é atribuir uma lista. Integração com list-detail
  adaptativo (`adaptive-navigation3`) para M10/M12.
- Navigation Compose 2.10.2: maduro, pilha interna ao `NavController`, limpeza
  por `popUpTo`.

**Bloqueio**
- **Portão na raiz (escolhido):** o estado de bloqueio fica fora do grafo.
  Bloqueado, só a tela de bloqueio é composta.
- Bloqueio como destino inicial do grafo: a correção depende de cada navegação
  limpar a pilha.

## Decisão

- `VaultSessionViewModel` (escopo da activity) guarda `LockState` e o
  `VaultNavigator`. Sobrevive a mudança de configuração; morte do processo
  reinicia bloqueado.
- `VaultApp` compõe `LockRoute` **ou** `VaultNavHost`, nunca os dois. Ao sair
  da composição, o `NavDisplay` descarta o estado salvável das entradas e o
  decorator `rememberViewModelStoreNavEntryDecorator` limpa os ViewModels das
  entradas (verificado no código-fonte de
  `lifecycle-viewmodel-compose` 2.11.1: `clearAllKeys()` no `onDispose` quando a
  activity não está destruída).
- Bloquear e desbloquear redefinem a pilha para `[Gallery]`.
- Rotas são objetos em memória, sem `kotlinx.serialization` e sem persistência
  da pilha (o app sempre reabre bloqueado).
- O portão observa o estado com `collectAsState` (não o variante
  lifecycle-aware) para refletir um bloqueio ocorrido com a activity parada já
  no primeiro frame após o retorno.

## Consequências

- M4 substitui `LockViewModel` (placeholder que aceita qualquer entrada de 6
  dígitos sem receber os valores) pela verificação do ADR 0003 e adiciona
  bloqueio automático e `FLAG_SECURE`.
- Nenhum dado sensível deve ir para `rememberSaveable`/`SavedStateHandle`: o
  Bundle de estado salvo sai do processo (system_server). Revisar no M14.
