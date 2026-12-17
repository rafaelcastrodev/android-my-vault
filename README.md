# Vault Android

Galeria privada de fotos e vídeos para Android, com criptografia em repouso,
offline e sem backup. Especificação: [`SPEC_Vault_Android.md`](SPEC_Vault_Android.md).
Decisões de arquitetura: [`docs/adr/`](docs/adr/README.md).

**Estado:** M1 concluído (navegação e design system). Ainda não há acesso a
mídia nem autenticação real: a tela de bloqueio aceita qualquer sequência de 6
dígitos até o M4.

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

Relatórios: `app/build/reports/` (lint, `manifest-privacy/`) e
`app/build/outputs/androidTest-results/`.

Use o `adb` do SDK (`$ANDROID_HOME/platform-tools/adb`); misturar versões do
`adb` derruba o servidor.

## Garantias verificadas no build

- O manifesto mesclado não pode conter `INTERNET` nem permissões amplas de
  armazenamento/mídia; o build falha se uma dependência as adicionar.
- `allowBackup="false"` e `dataExtractionRules` excluindo backup em nuvem e
  transferência entre aparelhos.
- Lint e warnings do Kotlin tratados como erro; formatação ktlint obrigatória.

## Estrutura

Módulo único `app`, pacote `dev.myvault`, subpacotes por responsabilidade
(`core/*`, `data/*`, `domain/*`, `feature/*`), conforme a seção 3.3 da spec,
mais `app/` (raiz da UI, portão de bloqueio e navegação) e
`core/designsystem/` (tema e componentes). Rotas e componentes:
[`docs/navigation.md`](docs/navigation.md).

Ícones: [Material Symbols](https://github.com/google/material-design-icons)
(Apache 2.0), copiados como vector drawables em `res/drawable/ic_*.xml`.

## Limites

Sem backup: desinstalar o app, limpar seus dados, resetar o aparelho ou perder
as chaves do Keystore torna o conteúdo irrecuperável.
