# ADR 0009 — PIN, biometria e bloqueio

**Status:** Aceita (M4, 2026-12-17). D1–D6 foram aprovadas antes da
implementação. As escolhas derivadas, listadas em "Escolhas de
implementação", não mudam nenhuma decisão aprovada.

## Contexto

O M3 entregou o slot de PIN sem UI (ADR 0008). O M4 controla o acesso ao
cofre: primeiro acesso, tela de bloqueio, limitação de tentativas, slot
biométrico, bloqueio automático e `FLAG_SECURE`. O ADR 0003 fixou a política
(opção B, PIN de 6 dígitos, atraso progressivo) e o ADR 0006 o portão de
bloqueio na raiz da UI. Este ADR registra as decisões que faltavam.

## D1 — Escopo

- Primeiro acesso, nesta ordem: aviso de que não existe recuperação → PIN →
  confirmação → criação com indicador de progresso (~3 s) → oferta de
  biometria (só quando há biometria forte cadastrada).
- Tela de bloqueio com PIN e biometria, limitação de tentativas, bloqueio
  automático com política fixa, `FLAG_SECURE` e
  `setRecentsScreenshotEnabled(false)` na única activity.
- Configurações: "Bloquear agora" e um toggle de biometria.
- Ficam para o M14: tela de troca de PIN e configuração do tempo de bloqueio.

## D2 — Bloqueio automático

> **Substituída no M14 pela D1 do ADR 0019:** tempo configurável
> ("Imediatamente", 30 s, 1 min, 5 min), tela apagada sempre bloqueia,
> verificação do prazo em `onStart` antes do primeiro frame. "Imediatamente"
> continua sendo o padrão e reproduz o comportamento abaixo.

- `MainActivity.onStop` bloqueia imediatamente, exceto quando
  `isChangingConfigurations` (rotação).
- Bloquear fecha o banco (fora da main thread) e zera as chaves na hora.
- Sem tolerância em segundo plano e sem timer de inatividade.
- Nenhuma exceção antecipada para o Photo Picker (M6) ou para o
  `createDeleteRequest` (M7); esses fluxos precisarão de uma exceção aprovada.

## D3 — Sessão

```
VaultApplication ── AppContainer (DI manual, sem Hilt)
                    ├─ VaultSession<VaultDatabaseHandle>   dono de UnlockedVaultKeys + banco aberto
                    └─ VaultAccess                         portão, criação, desbloqueio, biometria, bloqueio
MainActivity ── VaultSessionViewModel (só observa o portão; dono da pilha de navegação)
```

- `VaultSession` tem escopo de aplicação. Cada `lock()` incrementa a
  geração. O desbloqueio lê a geração antes do trabalho lento (PBKDF2, prompt
  biométrico) e a entrega a `open()`. Se houve bloqueio no meio, o resultado
  é descartado: as chaves são zeradas e o banco aberto é fechado.
- O banco é aberto depois do desbloqueio, em `Dispatchers.IO`, e a chave é
  validada com uma consulta (`SELECT count(*) FROM sqlite_master`) antes de a
  sessão ser considerada aberta (`VaultDatabaseOpener`).
- As operações lentas rodam no escopo da aplicação, não no da tela. Se a tela
  sumir no meio da derivação, a contabilidade de tentativas termina.
- Uma reabertura espera o fechamento em segundo plano do handle anterior.

## D4 — Tentativas

- Arquivo `noBackupFilesDir/vault/keys/attempts.state`, gravado com
  `AtomicFiles` (temporário, `fsync`, validação, rename e `fsync` do
  diretório):
  `"MVKA" | versão (1) = 1 | falhas (4, BE) | bootCount (4, BE) | últimaFalha elapsedRealtime (8, BE)`.
- O contador é incrementado e persistido **antes** da PBKDF2. Matar o
  processo durante a derivação não devolve a tentativa.
- Só `InvalidPin` mantém o incremento. Qualquer outro erro restaura o estado
  anterior. Sucesso por PIN ou por biometria zera o contador.
- Atraso a partir do 5º erro: 30 s·2^(n−5), com teto de 1 h (30 s, 1 min,
  2 min, …, 32 min, 1 h).
- O tempo é medido com `elapsedRealtime` e `Settings.Global.BOOT_COUNT`.
  Depois de um reinício (ou com o relógio voltando), o atraso em vigor
  recomeça completo, uma única vez. O novo ponto de partida é persistido.
- A biometria continua disponível durante o atraso do PIN.
- A verificação do PIN atual em Configurações (ativar biometria) passa pelo
  mesmo limitador.
- Como no ADR 0003, isso não impede ataque com root: o arquivo não é
  autenticado. O ataque continua preso ao `K_pin` do aparelho e à PBKDF2.

## D5 — Slot biométrico

```
bio.slot = "MVKB" | versão (1) = 1 | iv (12) | AES-256-GCM_{K_bio}(payload v1, aad = "MVKB" | versão)
```

- O payload é o mesmo do slot de PIN (ADR 0008, D2): chave do banco + keyset
  Tink. O IV é escolhido pelo Keystore.
- `K_bio` (alias `dev.myvault.bio_slot.v1`): AES-256-GCM,
  `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)`,
  `setInvalidatedByBiometricEnrollment(true)`,
  `setUnlockedDeviceRequired(true)`, sem StrongBox. Cada cifragem e cada
  decifragem exigem `BiometricPrompt` com `CryptoObject`.
- Ativação no primeiro acesso: só a digital (o payload vem da sessão recém
  criada). Ativação em Configurações: PIN atual (contado como tentativa) +
  digital. Desativação: sem PIN; apaga o slot e depois `K_bio`.
- O payload pendente entre o início da ativação e o prompt fica em memória no
  `VaultAccess` e é zerado ao bloquear, ao cancelar ou ao concluir.
- `KeyPermanentlyInvalidatedException` é detectada ao abrir a tela de
  bloqueio (quando ela volta a `RESUMED`, na inicialização da cifra, antes do
  prompt). Nesse caso o app
  apaga o slot e `K_bio`, avisa uma vez e segue só com PIN.
- `changePin` mantém o slot biométrico (o payload não muda).
  `rotateContentKey` o apaga depois de validar o PIN e antes de gravar o novo
  slot de PIN. `create` apaga um slot biométrico órfão.
- Dependências: `androidx.biometric:biometric` e `biometric-compose` 1.4.0
  (`maven-metadata.xml` do Google Maven: `latest`/`release` = 1.4.0).
  `rememberAuthenticationLauncher` funciona com `ComponentActivity`. O
  manifesto da biblioteca declara `USE_FINGERPRINT` (usado só abaixo da API
  28), removido com `tools:node="remove"`. O manifesto mesclado pede apenas
  `USE_BIOMETRIC`, uma permissão normal, além da permissão de assinatura
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` do androidx.core que já existia.
  O build agora falha com qualquer permissão fora dessa lista.
- A biblioteca traz por transitividade `appcompat` e `fragment`, sem
  permissões novas.

## D6 — Estados irrecuperáveis

| Slot de PIN | Banco | Portão |
|---|---|---|
| ausente | ausente | primeiro acesso |
| ausente | presente | irrecuperável |
| presente, cabeçalho e tag válidos com `K_pin` | qualquer | bloqueio |
| `SlotCorrupted`, `UnsupportedSlotVersion`, `KeyUnavailable` | qualquer | irrecuperável |

- A verificação roda sem o PIN (`VaultKeyManager.checkSlot`: cabeçalho, `K_pin`
  presente e tag HMAC independente do PIN), na inicialização e sempre que o
  app volta ao primeiro plano bloqueado. Os mesmos erros, quando aparecem num
  desbloqueio, também levam à tela irrecuperável.
- A tela irrecuperável é bloqueante, com mensagem genérica e sem ação de
  apagar.
- `KeystoreFailure` é tratado como transitório: o app mostra a tela de
  bloqueio e o erro aparece por tentativa.

## Escolhas de implementação

Derivadas das decisões acima e registradas para revisão:

- **Estado de tentativas ilegível:** conta como 5 falhas (primeiro atraso, 30 s)
  e é regravado. Falha fechada sem prender o usuário por muito tempo.
- **Slot biométrico ilegível ou que falha na autenticação GCM:** recebe o
  mesmo tratamento da invalidação (apaga slot e `K_bio`, aviso único, só PIN).
  O slot de PIN guarda o mesmo payload, então nada se perde.
- **Banco que não abre com a chave correta** (I/O, arquivo danificado): erro
  genérico na tela de bloqueio e nova tentativa possível. O contador já foi
  zerado, porque o PIN estava certo. Não é tratado como irrecuperável porque
  pode ser transitório.
- **Prompt biométrico automático:** a tela de bloqueio prepara a cifra de
  `K_bio` quando volta a `RESUMED`, e não no evento de bloqueio. Esse evento
  acontece em `onStop`, muitas vezes com a tela já apagada e o aparelho
  bloqueado, e `setUnlockedDeviceRequired` faria a preparação falhar. O
  prompt aparece uma vez por bloqueio. "Usar PIN" o fecha; o botão de digital
  o reabre.
- **Segundo plano durante o primeiro acesso:** uma entrada parcial é zerada e
  o fluxo volta ao aviso. Uma criação já em andamento termina, mas seu
  desbloqueio é descartado pela geração. O app volta na tela de bloqueio e a
  oferta de biometria fica para Configurações.
- **ViewModels da tela de bloqueio e do primeiro acesso** têm escopo da
  activity e se reiniciam a cada evento de bloqueio. O de Configurações tem
  escopo de entrada de navegação e é descartado ao bloquear (ADR 0006).
- **FLAG_SECURE e janelas separadas:** nenhuma tela do M4 usa `Dialog` ou
  `Popup` do Compose, que são janelas próprias. A entrada de PIN de
  Configurações é uma tela dentro da mesma janela. O prompt biométrico é
  janela do sistema.

## Testes

- JVM: política e formato de tentativas, persistência antes da verificação
  com processo "morto" no meio, cancelamento, reinício (boot count), relógio
  voltando, arquivo corrompido; formato do slot biométrico com chave JCA
  (adulteração de cada byte, truncamento, versão, AAD, outra chave, IV
  único); `BiometricSlotManager` (invalidação, chave ausente, slot ilegível,
  erro transitório); `VaultKeyManager` (`checkSlot`, `changePin` mantém e
  `rotateContentKey` apaga o slot biométrico); corrida `VaultSession` ×
  bloqueio; `VaultAccess` (portão D6, PIN errado e certo, atraso com
  biometria disponível, bloqueio durante o desbloqueio, PIN zerado);
  estados de `LockViewModel`, `SetupViewModel`, `SettingsViewModel` e
  `VaultSessionViewModel`.
- Instrumentados (ZF525JVG7R): `KeyInfo` de `K_bio`; `FLAG_SECURE` na janela
  e `screencap` preto com controle sem a flag; fluxo completo pela UI
  (criar → bloquear → PIN errado → PIN certo → banco aberto); segundo plano
  deixa o app bloqueado; rotação não bloqueia; `SecretExposureTest` estendido
  ao fluxo do `VaultAccess` (PINs, chave do banco, material do keyset e
  conteúdo do banco fora do logcat e dos arquivos).
- Manuais: desbloqueio pela digital e invalidação por nova digital
  cadastrada (resultados abaixo).

## Resultados no aparelho

moto g86 5G (ZF525JVG7R), Android 17, 2026-12-17:

- `connectedDebugAndroidTest`: 67 testes, 0 falhas. `KeyInfo` de `K_bio`:
  256 bits, GCM, autenticação por uso (`AUTH_BIOMETRIC_STRONG`, validade 0),
  invalidada por novo cadastro, TEE e não exportável. Sem autenticação, a
  cifra recusa a operação. O `screencap` da tela de bloqueio sai preto; sem a
  flag, o controle mostra o teclado. A criação pela UI leva cerca de 3 s, e o
  desbloqueio por PIN termina dentro do limite de 20 s do teste.
- Release minificado (R8) assinado com a chave de debug, fora do
  repositório: criação, PIN errado, PIN certo, banco aberto e bloqueio em
  segundo plano funcionaram, sem exceções no logcat. As regras de keep do
  próprio Tink e do protobuf sombreado bastam; nenhuma regra foi adicionada.
- Manual, no release, por logcat do sistema: a ativação da digital em
  Configurações (PIN + digital) autenticou e gravou o slot. Ao voltar do
  segundo plano, o prompt automático apareceu, o que só acontece com o slot
  presente e `K_bio` inicializável. **Desbloqueio pela digital: não
  verificado no aparelho**; o prompt foi cancelado e o desbloqueio foi feito
  por PIN. **Invalidação por nova digital: não executada.** O comportamento
  da Motorola nesse caso segue sem confirmação. Ele é coberto apenas pelos
  testes JVM (chave falsa) e pelo teste instrumentado de chave ausente.
  Em 2026-12-17 o usuário dispensou a verificação manual dos dois itens; eles
  deixam de bloquear o M6 e seguem sem confirmação no aparelho.

## Consequências

- O ADR 0003 ganha o formato concreto do slot biométrico e da limitação de
  tentativas. O ADR 0006 passa a ter sessão de escopo de aplicação e um
  portão com cinco estados.
- Os fluxos externos do M6 (Photo Picker) e do M7 (`createDeleteRequest`)
  levam a activity a `onStop` e hoje bloqueariam o app. Eles precisam de
  uma exceção aprovada no M6.
- A troca de PIN (M14) deve usar `changePin`, que mantém o slot biométrico,
  e passar pelo `PinAttemptLimiter`. Implementado assim no M14
  (ADR 0019, D3).
