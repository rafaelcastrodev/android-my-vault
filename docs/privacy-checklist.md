# Checklist de privacidade (M14)

Revisão do M14 (spec, seção 10; ADR 0019). Cada item traz a evidência que o
sustenta: um teste (JVM em `app/src/test`, instrumentado em
`app/src/androidTest`, rodado no moto g86 5G, Android 17) ou um comando.

Status:

- **OK:** verificado pela evidência.
- **Aceito:** limite conhecido e documentado.
- **Não verificado:** não foi possível testar; o motivo está registrado.

## Rede e SDKs

| Item | Evidência | Status |
|---|---|---|
| Sem `INTERNET` e sem permissões amplas de armazenamento/mídia | `verifyReleaseManifestPrivacy`/`verifyDebugManifestPrivacy` (build); `SecurityPostureTest.internetPermissionIsNotRequested`, `.broadStoragePermissionsAreNotRequested` | OK |
| Permissões limitadas à allowlist (`USE_BIOMETRIC`, `HIDE_OVERLAY_WINDOWS`, permissão de receiver do androidx.core) | `verify*ManifestPrivacy`; `SecurityPostureTest.onlyAllowlistedPermissionsAreRequested`; `aapt2 dump permissions` no APK de release | OK |
| Sem analytics, anúncios, rastreamento ou backend | `res/raw/third_party_components.txt` (132 componentes, todos AndroidX/Kotlin/Google/Tink/SQLCipher/Coil/okio/Guava); `verifyReleaseThirdPartyNotices` falha com um componente novo fora da lista | OK |
| Sem dependência funcional de rede | Sem `INTERNET`, o processo não abre sockets; todos os fluxos são testados offline no aparelho | OK |

## Backup e transferência

| Item | Evidência | Status |
|---|---|---|
| `allowBackup="false"` e `dataExtractionRules` excluindo nuvem e D2D | `verify*ManifestPrivacy`; `SecurityPostureTest.backupIsDisabled` | OK |
| Backup recusado pelo sistema | `BackupAndOverlayTest.backupManagerRefusesTheApp` (`bmgr backupnow dev.myvault` → "Backup is not allowed") | OK |
| Transferência entre aparelhos (D2D) | Exige um segundo aparelho (ADR 0001) | Não verificado |
| Bloco de metadados de dependências fora do APK | `dependenciesInfo { includeInApk = false; includeInBundle = false }` | OK |

## Logs, clipboard, notificações, intents

| Item | Evidência | Status |
|---|---|---|
| Código do app sem `android.util.Log` | `grep -rn "android.util.Log\|Log\.[dviwe](" app/src/main/java` → nada | OK |
| Release sem chamadas de log (inclusive de bibliotecas) | R8 `-assumenosideeffects` (ADR 0019, D5); `dexdump -d classes.dex \| grep -c 'Landroid/util/Log;'` → 0 no APK de release | OK |
| Nenhum PIN no logcat (desbloqueio, troca de PIN com PIN atual e novo) | `SecretExposureTest` (PIN certo, errado e novo da troca); `PinChangeUiTest` (logcat do processo sem os dois PINs) | OK |
| Erros de bibliotecas invisíveis no release | Consequência da remoção dos logs; diagnosticar com o build debug | Aceito |
| Sem clipboard | `grep -rln "ClipboardManager\|LocalClipboard\|setPrimaryClip" app/src/main/java` → nada | OK |
| Sem notificações | `grep -rln "Notification" app/src/main/java` → nada; nenhum serviço em primeiro plano | OK |
| Intents e componentes | Manifesto mesclado de release: só `MainActivity` exportada (launcher, nenhum extra lido); `ProfileInstallReceiver` exportado mas protegido por `android.permission.DUMP`; `InitializationProvider` e `MultiInstanceInvalidationService` não exportados | OK |
| Nenhum ID, nome ou caminho em intents enviados | O app só envia o Photo Picker e o `createDeleteRequest` do sistema (ADR 0011, ADR 0012); nenhum `putExtra` no código | OK |

## Tela, recentes e overlays

| Item | Evidência | Status |
|---|---|---|
| Sem capturas, gravação de tela ou miniatura em recentes | `FLAG_SECURE` + `setRecentsScreenshotEnabled(false)` (ADR 0009); diálogos com `SecureFlagPolicy.SecureOn` | OK |
| Overlays de outros apps ocultos | `Window.setHideOverlayWindows(true)`; `BackupAndOverlayTest.activityWindowHidesNonSystemOverlays` (`dumpsys window` mostra `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`); `SecurityPostureTest.hideOverlayWindowsIsRequestedAndGranted` | OK |

## Bloqueio

| Item | Evidência | Status |
|---|---|---|
| "Imediatamente" (padrão) bloqueia em `onStop` | `AutoLockTest`; `AutoLockFlowTest.immediateIsTheDefaultAndLocksOnStop` | OK |
| Prazo conferido antes do primeiro frame (`elapsedRealtime` + `BOOT_COUNT`) | `AutoLockTest`; `AutoLockFlowTest` (relógio deslocado, `BOOT_COUNT` trocado) | OK |
| Tela apagada bloqueia (primeiro plano e segundo plano durante o prazo) | `ScreenOffLockTest` (opt-in, `KEYCODE_SLEEP` real) | OK |
| Tela apagada com o processo congelado (broadcast enfileirado pelo Android 14+) | Receiver mantido depois do retorno; `AutoLockTest.screenOffDeliveredAfterTheReturnStillLocks`. A entrega a um processo de fato congelado não foi reproduzida no aparelho | Aceito (mitigado; ADR 0019) |
| Player pausa em segundo plano | `PlayerFlowTest.goingToTheBackgroundDuringTheGracePeriodPausesPlayback` | OK |
| Troca de PIN interrompida por bloqueio | Escrita atômica do slot; aviso na tela de bloqueio; `VaultAccessPinChangeTest` | OK |

## Caches, estado salvo e temporários

| Item | Evidência | Status |
|---|---|---|
| Coil sem cache em disco; cache em memória limpo no bloqueio | `VaultImageLoader` (`diskCache(null)`, ADR 0013); testes do M8 | OK |
| Media3 sem cache em disco | Nenhum `SimpleCache` (ADR 0016); `PrivacyScanTest` | OK |
| Bundle e estado salvo sem dados sensíveis (ADR 0006) | `rememberSaveable` só em `PlayerChrome` (dois booleanos); nenhum `SavedStateHandle`; chaves das rotas opacas (`toString` fixo); pilha só em memória | OK |
| Nenhum arquivo em claro depois de importar, ver e reproduzir | `PrivacyScanTest`: varre `dataDir`, caches e diretórios externos do app em busca de trechos dos originais; todo arquivo novo está em `objects/`, `thumbs/` ou é o banco; `tmp/` vazio | OK |
| Nada gravado no MediaStore | `PrivacyScanTest` (consulta das contribuições do app → 0) | OK |

## Banco e metadados

| Item | Evidência | Status |
|---|---|---|
| Banco inteiro cifrado (SQLCipher) | `VaultDatabaseEncryptionTest` (sem cabeçalho `SQLite format 3`, sem texto em claro) | OK |
| Preferências no banco cifrado | `app_settings` (esquema v3); `VaultDatabaseMigrationTest` (2→3, 1→3, fábrica de produção) | OK |
| Nenhum nome de arquivo original guardado | Modelo do ADR 0007/0011 | OK |

## Limites e perda de dados

| Item | Evidência | Status |
|---|---|---|
| Aviso de perda permanente e limites no app | Configurações → Sobre (`settings_about_no_backup`, `settings_about_limits`); README "Limites" | OK |
| Root, malware com privilégios, extração física avançada | Fora do modelo de ameaça (spec, seção 2) | Aceito |
| Exclusão não garante apagamento físico no flash | ADR 0018; aviso nas confirmações | Aceito |
