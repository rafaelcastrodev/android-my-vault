# ADR 0019 — Configurações, hardening e privacidade

**Status:** Aceita (M14, 2026-12-22). O usuário aprovou D1–D6 em
2026-12-22, antes de qualquer código, conforme `CLAUDE.md`, seção "Antes de
qualquer alteração", item 4. As "Escolhas derivadas" vêm do pedido do M14 e
não mudam nenhuma decisão aprovada.

## Contexto e escopo

O M13 terminou em `6dd039c`. O M14 (spec, seção 10) entrega a tela de
Configurações completa (tempo de bloqueio, troca de PIN, armazenamento,
sobre, licenças), a revisão de privacidade e o hardening do build de
release. Fora do escopo: importação em lote, testes de volume e o restante
do M15.

Esquema do banco: v2 → **v3** (tabela `app_settings`, migração testada).
Formato cifrado v1 inalterado.

## D1 — Bloqueio automático com tolerância (substitui a D2 do ADR 0009)

**A — Escolhida.** Opções "Imediatamente" (padrão), 30 s, 1 min e 5 min em
segundo plano.

- `MainActivity.onStop` (exceto troca de configuração) chama
  `AutoLock.onStop(interactive)`. Bloqueia na hora com "Imediatamente", com a
  tela já apagada (`!PowerManager.isInteractive`) ou com o Vault fechado. Nos
  demais casos guarda em memória um prazo
  (`elapsedRealtime` + tempo, mais `Settings.Global.BOOT_COUNT`).
- `MainActivity.onStart`, **antes** de `super.onStart()` e portanto antes do
  primeiro frame, chama `AutoLock.onStart()`. Ele bloqueia se o prazo passou,
  se o `BOOT_COUNT` mudou ou se `elapsedRealtime` voltou para trás. Essa
  verificação é a garantia.
- Durante o prazo, um receiver de `ACTION_SCREEN_OFF` registrado em contexto
  (`RECEIVER_NOT_EXPORTED`; broadcast protegido) bloqueia. Um timer no
  escopo da aplicação bloqueia no vencimento. Os dois são *best effort*: um
  processo congelado não executa nenhum deles até voltar a rodar.
- O player pausa em `ON_STOP` (`LifecycleEventEffect`). Uma importação em
  andamento continua até o bloqueio, que a cancela como antes (ADR 0011).
- O prazo vive só em memória: a morte do processo sempre reinicia bloqueado.

Rejeitadas: timer persistido em disco (nada a ganhar: o processo novo já
começa bloqueado) e `AlarmManager` (permissão e entrega em processo
congelado iguais ao receiver).

### Tela apagada com o processo congelado (risco verificado e mitigado)

A página de mudanças de comportamento do Android 14
(https://developer.android.com/about/versions/14/behavior-changes-all,
lida em 2026-12-22) diz que o sistema pode enfileirar broadcasts
registrados em contexto enquanto o app está em estado *cached*. Eles são
entregues quando o app sai desse estado, por exemplo ao voltar ao primeiro
plano, e várias instâncias podem ser fundidas em uma.

Consequência para a primeira versão do código: `onStart` cancelava o
registro do receiver. Um `SCREEN_OFF` enfileirado e entregue depois de
`onStart` seria descartado, e o Vault continuaria aberto depois de a tela
apagar durante o prazo.

**Mitigação (dentro da D1: "tela apagada sempre bloqueia").** O receiver
continua registrado depois de um retorno dentro do prazo. Ele só é
removido:

- no próximo `onStop` que bloqueia;
- no próprio `SCREEN_OFF`, que bloqueia se o Vault estiver aberto;
- no vencimento do timer;
- num `onStart` com prazo vencido.

Assim, a entrega antes ou depois de `onStart` bloqueia do mesmo jeito.

- Testes JVM: `AutoLockTest.screenOffDeliveredAfterTheReturnStillLocks` e
  os testes de fim de escuta.
- Verificado no aparelho com o processo em execução: `ScreenOffLockTest`,
  `KEYCODE_SLEEP` real, em primeiro e em segundo plano.
- **Não verificado no aparelho:** a entrega a um processo de fato congelado.
  O processo instrumentado não é congelado pelo sistema.
- Exposição residual: entre o retorno e a entrega do broadcast enfileirado.
  O retorno exige desbloquear o aparelho, pois a tela de bloqueio do sistema
  é segura neste aparelho.

### `BOOT_COUNT` na main thread

`Settings.Global.getInt` é lido em `onStop`/`onStart` na main thread. O
`Settings` mantém cache em processo, e a leitura é a mesma do
`PinAttemptLimiter` (ADR 0009, D4). O custo é aceito, porque o prazo precisa
ser decidido antes do primeiro frame. Se o valor não puder ser lido, ele
fica `null` e só se compara com outro `null`.

## D2 — Preferências no banco cifrado

**A — Escolhida.** Tabela `app_settings(key TEXT PRIMARY KEY, value TEXT)`
no SQLCipher. Esquema v3; a migração 2→3 cria só a tabela.

- Chaves `auto_lock` (`IMMEDIATE`/`30S`/`1M`/`5M`) e `gallery_order`
  (`NEWEST_FIRST`/`OLDEST_FIRST`). Códigos desconhecidos voltam ao padrão,
  e chaves desconhecidas são ignoradas.
- As preferências são lidas na abertura da sessão (`AppContainer`, dentro de
  `openDatabase`, antes de o portão mostrar o Vault) e mantidas em memória
  (`VaultPreferences`). Bloquear não as apaga. Um processo novo começa com os
  padrões até o desbloqueio, e o prazo só existe com o Vault aberto.
- Gravação: a memória muda primeiro e a linha é gravada num escopo de
  aplicação, sob mutex. Se a gravação falhar, a memória volta ao valor
  anterior (`compareAndSet`) e a tela mostra "Não foi possível salvar". A
  ordem da galeria é gravada sem esperar, como antes (ADR 0014, D5).

Rejeitadas: DataStore/SharedPreferences em claro (o tempo de bloqueio é
metadado de segurança) e um arquivo cifrado à parte (mais um formato).

## D3 — Troca de PIN

**A — Escolhida.**

- Fluxo: PIN atual → novo → confirmação → `VaultKeyManager.changePin`.
- O PIN atual passa pelo `PinAttemptLimiter`, com as mesmas tentativas e os
  mesmos atrasos do desbloqueio (`VaultAccess.verifyCurrentPin`).
- O PIN verificado fica em memória (`pendingCurrentPin`) só enquanto a
  sessão e a geração não mudam. Bloquear o apaga.
- Um novo PIN igual ao atual é recusado, com comparação em tempo constante,
  antes da confirmação e de novo no `changePin`.
- A troca roda no escopo da aplicação, em `NonCancellable`, e leva ~6 s
  (duas derivações PBKDF2 de ~2,9 s, ADR 0008). A tela mostra progresso, e
  voltar fica ignorado.
- O slot biométrico é mantido byte a byte: `changePin` só regrava o slot de
  PIN, de forma atômica (ADR 0008).

### Bloqueio no meio da troca (risco verificado)

Se o app bloquear durante a regravação, a troca continua até o fim. Isso
vale para "Imediatamente", tela apagada ou "Bloquear agora". A escrita
atômica do slot garante que vale o PIN antigo ou o novo, nunca um slot
parcial.

A tela de bloqueio mostra um aviso em memória (`PinChangeNotice`):

- enquanto roda: troca em andamento; se o PIN atual não funcionar, aguardar
  alguns segundos e usar o novo;
- depois: troca concluída (usar o novo PIN) ou não concluída (usar o PIN
  anterior).

O aviso some no próximo desbloqueio bem-sucedido. Se o processo morrer
antes do fim da escrita, vale o PIN antigo e não há aviso: o slot é gravado
em arquivo temporário e renomeado.

Testes: `VaultAccessPinChangeTest` (JVM, `VaultKeyManager` real) cobre
bloqueio no meio → aviso → novo PIN válido, e falha → aviso de PIN antigo.

## D4 — Licenças

**A — Escolhida.** Tela "Licenças" (rota `Licenses` acima de
Configurações). Textos estáticos em `res/raw`, lidos em IO:

- `third_party_components.txt`: 132 coordenadas `grupo:nome` e a licença de
  cada uma;
- `license_apache_2_0.txt`: texto da Apache 2.0;
- `license_sqlcipher.txt`: licença da SQLCipher Community Edition (estilo
  BSD), baixada de
  `https://www.zetetic.net/sqlcipher/license/SQLCIPHER_COMMUNITY_EDITION_LICENSE.txt`
  em 2026-12-22.

A tarefa Gradle `verify<Variant>ThirdPartyNotices` (release; dependência de
`check` e `assemble`) percorre o grafo resolvido do `runtimeClasspath` da
variante. Ela ignora BOMs (categoria `platform`) e módulos-raiz KMP sem
artefato próprio, e falha se algum componente embarcado faltar na lista.
Componentes listados mas não embarcados aparecem só no relatório
(`build/reports/third-party/release.txt`). Teste negativo: com uma linha
removida, a tarefa falhou citando o componente; com a linha restaurada,
passou.

## D5 — Release

- `abiFilters "arm64-v8a"` só no `release`. O debug mantém todas as ABIs
  para emuladores. O lint `ChromeOsAbiSupport` foi desativado com
  justificativa, porque o único alvo é o aparelho do usuário.
- R8 remove todas as chamadas de `android.util.Log`:
  - `-assumenosideeffects` em `v/d/i/w/e/wtf/println/isLoggable/getStackTraceString`;
  - `-assumevalues isLoggable → false`.
- O Media3 formata o throwable com `getStackTraceString`, cujo retorno é
  usado, antes de chamar o logger. Por isso o wrapper
  `androidx.media3.common.util.Log` recebe a mesma regra.
- Verificação: `dexdump -d` no `classes.dex` do APK de release não mostra
  nenhuma ocorrência de `Landroid/util/Log;`.
- **Risco aceito:** erros de bibliotecas (SQLCipher, Media3, Coil, Room)
  ficam invisíveis no logcat do release. O diagnóstico usa o build debug,
  que mantém os logs das bibliotecas. O código do app não tem nenhum log.

## D6 — Overlays

**A — Escolhida.** `Window.setHideOverlayWindows(true)` na única activity.
A permissão normal `HIDE_OVERLAY_WINDOWS` entra:

- na allowlist de `verifyManifestPrivacy`;
- em `SecurityPostureTest`, que confere que ela foi solicitada e concedida;
- no teste da allowlist inteira de permissões.

`BackupAndOverlayTest` confere no `dumpsys window` que a janela do app tem
`HIDE_NON_SYSTEM_OVERLAY_WINDOWS`.

## Escolhas derivadas

- **Armazenamento** em Configurações: contagem de fotos e vídeos
  (`GROUP BY mediaKind`), espaço do Vault (soma dos arquivos sob a raiz do
  Vault: objetos, miniaturas, chaves e banco, sem seguir links simbólicos) e
  espaço livre do aparelho (`getUsableSpace`). O cálculo roda em IO, e
  nenhum caminho aparece na tela.
- **Sobre:**
  - versão (`BuildConfig.VERSION_NAME`, com `buildConfig = true`);
  - aviso de perda permanente: sem backup nem recuperação; desinstalar,
    limpar os dados, resetar o aparelho, esquecer o PIN, perder as chaves do
    aparelho ou danificá-lo torna o conteúdo irrecuperável;
  - limites de segurança: protege o conteúdo em repouso e as telas contra
    capturas, mas não protege contra root, malware com privilégios ou
    extração física avançada; excluir não garante apagamento físico no
    flash nem remove cópias do original em nuvem ou em outros apps.
- `dependenciesInfo { includeInApk = false; includeInBundle = false }`: o
  bloco de metadados de dependências (cifrado para a Play) não vai no APK.
- `docs/privacy-checklist.md`: item, evidência (teste ou comando) e status.

## Revisão de privacidade (resumo; detalhes no checklist)

- **Logs:**
  - nenhum `android.util.Log` no código do app (`grep`);
  - R8 remove os das bibliotecas no release (D5);
  - `PinChangeUiTest` e `SecretExposureTest` procuram os dois PINs da troca
    no logcat do processo e não os encontram.
- **Clipboard e notificações:** nenhum uso de `ClipboardManager` ou de
  notificações (`grep`).
- **Intents:**
  - a única activity exportada é a do launcher, sem extras lidos;
  - o `ProfileInstallReceiver` é exportado, mas exige `DUMP` (só shell ou
    sistema);
  - provider e serviço do Room não são exportados.
- **Recentes:** `FLAG_SECURE` + `setRecentsScreenshotEnabled(false)`
  (ADR 0009).
- **Caches de bibliotecas:**
  - Coil só em memória (`diskCache(null)`), limpo no bloqueio (ADR 0013);
  - Media3 sem `SimpleCache` (ADR 0016).
- **Bundle e estado salvo (ADR 0006):**
  - `rememberSaveable` só guarda `PlayerChrome` (dois booleanos);
  - as rotas do Navigation 3 levam tokens opacos (ADR 0017);
  - nenhum PIN, ID, nome ou caminho em `SavedStateHandle`.
- **Metadados no banco:** só no SQLCipher (ADR 0007). A tabela nova guarda
  dois códigos.
- **Temporários e varredura no aparelho:** `PrivacyScanTest` importa uma foto
  e um vídeo, abre a foto, reproduz o vídeo e bloqueia, depois varre
  `dataDir`, caches e diretórios externos do app. Resultado:
  - nenhum arquivo contém trechos dos originais;
  - todo arquivo novo está em `objects/`, `thumbs/` ou é o banco;
  - `tmp/` está vazio;
  - nada foi gravado no MediaStore.
- **Backup:** `bmgr backupnow dev.myvault` responde "Backup is not allowed"
  (`BackupAndOverlayTest`). A D2D (transferência entre aparelhos) continua
  não verificada, porque exige um segundo aparelho (ADR 0001).

## Testes

- **JVM:**
  - `AutoLockTest`: política e controlador, com relógio injetável;
  - `VaultAccessPinChangeTest`;
  - `PinChangeFlowTest`;
  - `SettingsViewModelTest`: tempo de bloqueio, armazenamento, versão e
    mensagens da troca;
  - `PreferencesTest`: códigos, padrão, falha de gravação, ordem
    persistida;
  - `StorageUsageTest`;
  - `LicensesTest`: lista sem o cabeçalho `#` do build;
  - `LockViewModelTest`: aviso da troca;
  - `VaultNavigatorTest`: licenças.
- **Instrumentados:**
  - `VaultDatabaseMigrationTest`: 2→3, 1→3 e v2 aberto pela fábrica de
    produção;
  - `PreferencesPersistenceTest`: bloqueio e container novo, simulando a
    morte do processo;
  - `AutoLockFlowTest`: prazo com relógio deslocado e `BOOT_COUNT`
    trocado;
  - `ScreenOffLockTest`: opt-in, `KEYCODE_SLEEP`;
  - `PinChangeUiTest`;
  - `SecretExposureTest` estendido;
  - `PrivacyScanTest`;
  - `BackupAndOverlayTest`;
  - `SecurityPostureTest`;
  - `AppNavigationTest`: armazenamento, versão e licenças;
  - `PlayerFlowTest`: pausa em segundo plano.

## Resultados (2026-12-22, moto g86 5G, Android 17)

- `./gradlew spotlessCheck check assembleRelease`: verde, com 582 testes JVM.
- `connectedDebugAndroidTest` completo: 175 testes, 1 falha intermitente
  (`StorageMaintenanceTest.maintenanceRunsAfterUnlockOnly`: o desbloqueio
  devolveu `Failed`). A mesma falha voltou uma vez num conjunto de 8 classes
  e não se repetiu em 7 execuções seguintes, sozinha ou combinada. A causa
  não foi identificada (ver limitações no relatório do M14).
- Depois das últimas mudanças, as classes afetadas passaram (24/24), assim
  como `ScreenOffLockTest` nos dois métodos, rodados um por vez.
- Correção encontrada pelos testes: o snackbar de Configurações era
  cancelado logo ao aparecer. Consumir a mensagem trocava a chave do
  `LaunchedEffect`, e isso já afetava as mensagens de biometria do M4. Agora
  ele é mostrado num escopo lembrado pela tela.
- Release assinado com a chave debug, fora do repositório, e instalado no
  aparelho. Foram percorridos:
  - criação do PIN, galeria e Configurações (armazenamento e versão);
  - "Após 1 minuto": aberto depois de 5 s em segundo plano, bloqueado
    depois de 65 s;
  - `force-stop`, desbloqueio com o tempo preservado, tela de Licenças.

## Consequências

- O ADR 0009, D2, fica substituído pela D1 deste ADR. A troca de PIN prevista
  no ADR 0009 está implementada.
- O ADR 0014, D5, ganha persistência da ordem (D2).
- O ADR 0007 passa ao esquema v3.
- O ADR 0001 registra ABI, R8 e `dependenciesInfo`.
- O ADR 0006 registra a revisão do Bundle e a rota `Licenses`.
- Para testar o release no aparelho, o APK é assinado com a chave debug
  fora do repositório. A assinatura de distribuição fica fora do escopo
  (uso pessoal). **M15 (ADR 0020, D4):** o release passa a ser assinado
  com a chave pessoal PKCS#12; procedimento em `docs/release.md`.
