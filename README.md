# Vault Android

Galeria privada de fotos e vídeos para Android, com criptografia em repouso,
offline e sem backup. Uso pessoal, um aparelho.

**Estado:** versão 1.1.1 (`versionCode` 4), que aceita Android 11+
([ADR 0023](docs/adr/0023-minimum-android-version.md)). A 1.1.0 acrescentou a
exportação para a galeria: na seleção, no visualizador ou no player, o usuário
devolve as mídias escolhidas ao aparelho, em `Pictures/Exportados` e
`Movies/Exportados`, e decide se elas continuam no Vault
([ADR 0021](docs/adr/0021-export-to-gallery.md)).

| Documento | Conteúdo |
|---|---|
| [`SPEC_Vault_Android.md`](SPEC_Vault_Android.md) | Requisitos, modelo de dados e limites de segurança |
| [`docs/adr/`](docs/adr/README.md) | Decisões de arquitetura, formatos e medições |
| [`docs/release.md`](docs/release.md) | Build assinado, guarda da chave e instalação |
| [`docs/plan-backup.md`](docs/plan-backup.md) | Plano vigente: backup e restauração, em 10 sessões, com o andamento |
| [`docs/plan-export-and-backup.md`](docs/plan-export-and-backup.md) | Plano da exportação (concluída) e fatos da plataforma |
| [`CLAUDE.md`](CLAUDE.md) | Regras de trabalho e ambiente |

## Requisitos

- JDK 17+ (testado com OpenJDK 21).
- Android SDK com `platforms;android-37.2` e `build-tools` 36.x
  (`ANDROID_HOME` ou `local.properties` com `sdk.dir`).
- Aparelho Android 11+ (API 30, ADR 0023) com depuração USB autorizada.
  Aparelho de referência: moto g86 5G, Android 17.

O Gradle é baixado pelo wrapper (`./gradlew`).

## Comandos

| Objetivo | Comando |
|---|---|
| Build debug | `./gradlew assembleDebug` |
| Verificação completa (formatação, lint, testes JVM, manifesto, licenças) | `./gradlew spotlessCheck check assembleRelease` |
| Formatar código | `./gradlew spotlessApply` |
| Instalar no aparelho | `./gradlew installDebug` |
| Testes instrumentados | `./gradlew connectedDebugAndroidTest` |
| Release assinado | `bash signing/release.sh` (ver [`docs/release.md`](docs/release.md)) |

Relatórios: `app/build/reports/` e `app/build/outputs/androidTest-results/`.

Use o `adb` do SDK (`$ANDROID_HOME/platform-tools/adb`); misturar versões do
`adb` derruba o servidor.

O release é `br.com.heavygo.maivault` e o debug,
`br.com.heavygo.maivault.debug`; os dois convivem no aparelho. **A suíte
instrumentada recria e apaga o Vault do debug** e desinstala o app no fim.
Não a rode num aparelho com um Vault debug que você queira manter.

## Verificações do build

- O manifesto mesclado só pode pedir permissões da lista fechada em
  `app/build.gradle.kts`; `INTERNET` e permissões amplas de armazenamento
  fazem o build falhar. O mesmo vale para backup habilitado.
- Lint e warnings do Kotlin são erros; formatação ktlint obrigatória.
- `verifyReleaseThirdPartyNotices`: toda dependência do release precisa estar
  em `app/src/main/res/raw/third_party_components.txt` (linha
  `grupo:nome — licença`), exibida na tela "Licenças".
- Mudança de esquema do banco (versão atual: 3, em `app/schemas/`) exige
  migração testada (`VaultMigrations`).
- O vetor dourado em `app/src/test/resources/crypto/` garante a leitura do
  formato cifrado v1; os arquivos `.bin` não podem mudar.

## Estrutura

Módulo único `app`, pacote `dev.myvault`:

| Pacote | Responsabilidade | ADRs |
|---|---|---|
| `app/` | Raiz da UI, portão de bloqueio, navegação, DI manual (`AppContainer`) | 0006, 0009 |
| `core/crypto`, `core/security` | Formato dos objetos, chaves, PIN e biometria | 0002, 0003, 0008, 0009 |
| `core/storage` | Objetos cifrados, espaço livre | 0004, 0010 |
| `core/database` | Room 3 + SQLCipher, migrações | 0007 |
| `core/session` | Sessão, bloqueio automático, manutenção pós-desbloqueio | 0009, 0010, 0019 |
| `core/designsystem` | Tema escuro e componentes | — |
| `data/*`, `domain/*` | Importação, exportação, miniaturas, vídeo, repositórios, casos de uso | 0011–0018, 0020, 0021 |
| `feature/*` | Telas | 0011–0021 |

## Testes opt-in

Pulados na suíte normal. Só contagens, tamanhos e tempos vão para o logcat.

```sh
./gradlew installDebug installDebugAndroidTest
ADB="$ANDROID_HOME/platform-tools/adb -s ZF525JVG7R"
R=br.com.heavygo.maivault.debug.test/androidx.test.runner.AndroidJUnitRunner
```

Benchmarks (argumentos opcionais no cabeçalho de cada teste):

```sh
# cipher_memory_security (ADR 0007, D3): um modo por processo; repetir com "on".
$ADB shell am instrument -w -e class dev.myvault.core.database.MemorySecurityBenchmarkTest -e vaultBenchmark off $R
$ADB logcat -d -s VaultDbBenchmark:I

# Tamanho de segmento e iterações PBKDF2 (ADR 0008, D3 e D4).
$ADB shell am instrument -w -e class dev.myvault.core.crypto.SegmentSizeBenchmarkTest -e vaultBenchmark segment $R
$ADB logcat -d -s VaultCryptoBenchmark:I
$ADB shell am instrument -w -e class dev.myvault.core.security.PinKdfBenchmarkTest -e vaultBenchmark pbkdf2 $R
$ADB logcat -d -s VaultKdfBenchmark:I

# Buffer do player (ADR 0016, D3).
$ADB shell am instrument -w -e class dev.myvault.data.video.VideoBufferBenchmarkTest -e vaultBenchmark video $R
$ADB logcat -d -s VaultVideoBenchmark:I
```

Tela apagada (ADR 0019, D1). Com tela de bloqueio segura, desbloqueie o
aparelho antes de cada método:

```sh
$ADB shell am instrument -w -e class dev.myvault.ScreenOffLockTest#sleepKeyInTheForegroundLocks -e vaultScreenOff on $R
$ADB shell am instrument -w -e class dev.myvault.ScreenOffLockTest#sleepKeyInTheBackgroundLocksDuringTheGracePeriod -e vaultScreenOff on $R
```

Robustez e desempenho (ADR 0020):

```sh
# Processo encerrado durante a importação, em duas fases (checkpoint: encrypting, offer ou deleting).
$ADB shell am instrument -w -e class dev.myvault.robustness.ProcessDeathImportTest \
  -e vaultKill phase1 -e vaultKillAt encrypting $R &
until $ADB logcat -d -s VaultKillTest:I | grep -q READY; do sleep 1; done
$ADB shell am force-stop br.com.heavygo.maivault.debug; wait
$ADB logcat -c
$ADB shell am instrument -w -e class dev.myvault.robustness.ProcessDeathImportTest -e vaultKill phase2 $R

# Armazenamento cheio real: enche a partição e apaga o preenchimento no fim.
$ADB shell am instrument -w -e class dev.myvault.robustness.DiskFullImportTest -e vaultDiskFull on $R
# Só se a execução for abortada no meio (a próxima execução também apaga):
$ADB shell "run-as br.com.heavygo.maivault.debug rm -rf /data/data/br.com.heavygo.maivault.debug/no_backup/test-filler"

# Arquivo acima de 2 GiB e vídeo longo ([-e vaultLargeMinutes 20]).
$ADB shell am instrument -w -e class dev.myvault.robustness.LargeMediaImportTest -e vaultLarge on $R

# Biblioteca de 5 000 itens; vaultPerfKeep mantém a biblioteca para o script.
$ADB shell am instrument -w -e class dev.myvault.performance.GalleryPerformanceTest -e vaultPerf on -e vaultPerfKeep on $R
$ADB logcat -d -s VaultGalleryPerf:I
# Flings e PSS: medir num build não depurável com R8 (procedimento no cabeçalho do script).
bash docs/gallery-perf.sh

# Upgrade com dados do esquema v2: preparar conforme o procedimento do ADR 0020.
$ADB shell am instrument -w -e class dev.myvault.robustness.UpgradeFromM13Test -e vaultUpgrade verify $R
```

## Licenças de terceiros

Lista completa em `app/src/main/res/raw/third_party_components.txt` e na tela
"Licenças". Tudo é Apache 2.0, exceto as indicadas na lista; o
[SQLCipher](https://www.zetetic.net/sqlcipher/license/) Community Edition usa
licença "BSD-style", que exige reproduzir o aviso no app. Ícones: Material
Symbols e Material Icons (Apache 2.0).

## Limites

- **Sem backup nem recuperação:** desinstalar o app, limpar seus dados,
  resetar o aparelho, esquecer o PIN ou perder as chaves do Keystore torna o
  conteúdo irrecuperável.
- **A cópia exportada fica fora da proteção do Vault:** não é cifrada, outros
  apps com acesso a fotos a leem e apps de nuvem podem enviá-la. Durante a
  exportação, apps com acesso a todos os arquivos leem até a cópia parcial.
- Não protege contra root, malware com privilégios ou extração física
  avançada.
- Excluir não garante apagamento físico no flash nem remove cópias do
  original em nuvem ou em outros apps.
