# Vault Android

Galeria privada de fotos e vídeos para Android, com criptografia em repouso,
offline e sem backup. Especificação: [`SPEC_Vault_Android.md`](SPEC_Vault_Android.md).
Decisões de arquitetura: [`docs/adr/`](docs/adr/README.md).

**Estado:** M3 concluído (cofre criptográfico e gerenciamento de chaves, sem
UI). Ainda não há acesso a mídia nem autenticação real: a tela de bloqueio
aceita qualquer sequência de 6 dígitos e o app não abre o banco em runtime;
a integração com o slot de PIN fica para o M4.

## Requisitos

- JDK 17+ (testado com OpenJDK 21).
- Android SDK com `platforms;android-37.2` e `build-tools` 36.x
  (`ANDROID_HOME` ou `local.properties` com `sdk.dir`).
- Aparelho Android 13+ (API 33) com depuração USB autorizada.
  Aparelho de referência: moto g86 5G, Android 17.

O Gradle é baixado pelo wrapper (`./gradlew`); checksum fixado em
`gradle/wrapper/gradle-wrapper.properties`.

## Comandos

| Objetivo | Comando |
|---|---|
| Build debug | `./gradlew assembleDebug` |
| Build release (sem assinatura até o M15) | `./gradlew assembleRelease` |
| Verificação completa (lint, testes JVM, privacidade do manifesto) | `./gradlew spotlessCheck check` |
| Formatar código | `./gradlew spotlessApply` |
| Instalar no aparelho | `./gradlew installDebug` |
| Testes instrumentados no aparelho | `./gradlew connectedDebugAndroidTest` |
| Só a verificação de manifesto | `./gradlew verifyDebugManifestPrivacy verifyReleaseManifestPrivacy` |
| Medição de `cipher_memory_security` (opt-in, um modo por processo) | ver abaixo |
| Benchmarks de segmento Tink e PBKDF2 (opt-in) | ver abaixo |

Relatórios: `app/build/reports/` (lint, `manifest-privacy/`) e
`app/build/outputs/androidTest-results/`.

Use o `adb` do SDK (`$ANDROID_HOME/platform-tools/adb`); misturar versões do
`adb` derruba o servidor.

Os testes instrumentados do banco usam SQLCipher real com chaves aleatórias
descartáveis, em `noBackupFilesDir/test-db-*` (apagado ao fim de cada teste).
Os de chaves usam o Keystore real com aliases `dev.myvault.test.<uuid>` e
diretórios `noBackupFilesDir/test-keys-*`/`test-exposure-*`, apagados ao fim.
Cada abertura de slot custa ~2,9 s no aparelho (PBKDF2, ADR 0008).

As medições opt-in são puladas na suíte normal. D3 do M2 (ADR 0007):

```sh
./gradlew installDebug installDebugAndroidTest
adb shell am instrument -w \
  -e class dev.myvault.core.database.MemorySecurityBenchmarkTest \
  -e vaultBenchmark off \
  dev.myvault.test/androidx.test.runner.AndroidJUnitRunner   # repetir com "on"
adb logcat -d -s VaultDbBenchmark:I
```

D3 e D4 do M3 (ADR 0008), tamanho de segmento e iterações PBKDF2. Só
tempos vão para o logcat; argumentos opcionais entre colchetes:

```sh
./gradlew installDebug installDebugAndroidTest
adb shell am instrument -w \
  -e class dev.myvault.core.crypto.SegmentSizeBenchmarkTest \
  -e vaultBenchmark segment \
  [-e vaultBenchmarkMiB 64 -e vaultBenchmarkRounds 3 -e vaultBenchmarkPauseS 30] \
  dev.myvault.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s VaultCryptoBenchmark:I

adb shell am instrument -w \
  -e class dev.myvault.core.security.PinKdfBenchmarkTest \
  -e vaultBenchmark pbkdf2 \
  [-e vaultBenchmarkIterations 600000,800000 -e vaultBenchmarkRounds 3 -e vaultBenchmarkPauseS 20] \
  dev.myvault.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s VaultKdfBenchmark:I
```

## Garantias verificadas no build

- O manifesto mesclado não pode conter `INTERNET` nem permissões amplas de
  armazenamento/mídia; o build falha se uma dependência as adicionar.
- `allowBackup="false"` e `dataExtractionRules` excluindo backup em nuvem e
  transferência entre aparelhos.
- Lint e warnings do Kotlin tratados como erro; formatação ktlint obrigatória.

## Banco de dados

Room 3 + SQLCipher (banco inteiro cifrado, chave bruta de 256 bits recebida
pela fábrica `VaultDatabaseFactory`). Esquema exportado em `app/schemas/`;
qualquer mudança exige migração testada. Modelo e decisões: ADR 0007.

## Criptografia e chaves

Detalhes e medições: ADR 0008.

- Objetos (`core/crypto`): `"MVLT" | formatVersion | keyId | ciphertext Tink`
  (AES-256-GCM-HKDF Streaming, segmentos de 64 KiB). A associated data
  vincula versão, tipo (`content`/`thumbnail`) e nome físico. Leitura por
  stream, channel e channel seekable; erros tipados (`VaultCryptoException`).
- Chaves (`core/security`): `K_pin` HMAC-SHA256 no Keystore (TEE). O slot
  `noBackupFilesDir/vault/keys/pin.slot` protege o keyset Tink e a chave de
  256 bits do banco, com PBKDF2-HMAC-SHA256 de 600 000 iterações. Cada
  tentativa de PIN exige o Keystore do aparelho. `VaultKeyManager` cria,
  abre, troca o PIN e rotaciona a chave de conteúdo.
- O vetor dourado do formato v1 (`app/src/test/resources/crypto/`) usa um
  keyset só de teste; ele garante que versões futuras continuem lendo o v1.

## Estrutura

Módulo único `app`, pacote `dev.myvault`, subpacotes por responsabilidade
(`core/*`, `data/*`, `domain/*`, `feature/*`), conforme a seção 3.3 da spec,
mais `app/` (raiz da UI, portão de bloqueio e navegação) e
`core/designsystem/` (tema e componentes). Rotas e componentes:
[`docs/navigation.md`](docs/navigation.md).

## Licenças de terceiros

- [SQLCipher](https://www.zetetic.net/sqlcipher/) Community Edition
  (Zetetic LLC), licença "BSD-style": exige atribuição e reprodução do aviso de
  licença nos materiais do app (<https://www.zetetic.net/sqlcipher/license/>).
  Exibição dentro do app prevista para o M14.
- [Tink](https://github.com/tink-crypto/tink-java) (`tink-android`) e suas
  dependências `gson`, `jsr305` e `error_prone_annotations`: Apache 2.0
  (declarado nos POMs). Exibição dos avisos no app prevista para o M14.
- Ícones: [Material Symbols](https://github.com/google/material-design-icons)
  (Apache 2.0), copiados como vector drawables em `res/drawable/ic_*.xml`.

## Limites

Sem backup: desinstalar o app, limpar seus dados, resetar o aparelho ou perder
as chaves do Keystore torna o conteúdo irrecuperável.
