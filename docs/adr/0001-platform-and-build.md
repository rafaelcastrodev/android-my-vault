# ADR 0001 — Plataforma, SDKs e build

**Status:** Aceita (M0, 2026-12-17)

## Contexto

App pessoal, instalado localmente em um único aparelho: moto g86 5G,
Android 17 (API 37). A spec pede `minSdk`/`targetSdk` baseados no aparelho e
nas exigências atuais da Play Store, versões estáveis e módulo único.

## Decisão

| Item | Valor | Motivo |
|---|---|---|
| `applicationId` / `namespace` | `dev.myvault` | Neutro. Trocar depois exige reinstalar e **perde todos os dados do Vault**; mudar só antes do M6 |
| `minSdk` | 33 | Photo Picker nativo, `MediaStore.createDeleteRequest` (30+), `dataExtractionRules` (31+), `PackageInfoFlags` (33+). Reduz ramos de compatibilidade sem depender só da API do aparelho |
| `targetSdk` | 37 | Mesma API do aparelho de teste; igual ou acima de qualquer exigência atual da Play Store (exigência não verificada nesta sessão) |
| `compileSdk` | 37.2 | Compose BOM 2026.12.00 exige ≥ 37.1 |
| AGP | 9.5.3 | Última estável; suporta até API 37; Gradle mínimo 9.6.0 |
| Gradle | 9.9.4 (wrapper com `distributionSha256Sum`) | Última estável |
| Kotlin | 2.5.0 via Kotlin embutido do AGP 9 | Plugin `org.jetbrains.kotlin.android` não é aplicado; declarar o plugin Compose 2.5.0 no topo alinha o KGP (verificado em `buildEnvironment`: 2.2.10 → 2.5.0) |
| JDK | 21 (toolchain do sistema), bytecode Java 17 | |
| Compose BOM | 2026.12.00 | |
| Módulos | Único `app`, pacotes por camada (seção 3.3 da spec) | |
| Formatação | Spotless 8.12.0 + ktlint 1.8.0 (`ktlint_official`) | |
| Lint | Android Lint com `warningsAsErrors`; checks de versão remota desabilitados | Evita falha por consulta de rede |
| Kotlin warnings | `allWarningsAsErrors = true` | |
| Release | R8 (`isMinifyEnabled`, `isShrinkResources`); revisão de regras no M14 | |

## Guardas de privacidade no build

- `verify<Variant>ManifestPrivacy` (dependência de `assemble*` e `check`) lê o
  **manifesto mesclado** e falha se houver `INTERNET`, permissões amplas de
  armazenamento/mídia, `allowBackup` diferente de `false` ou ausência de
  `dataExtractionRules`. Testado negativamente injetando `INTERNET`.
- `SecurityPostureTest` (instrumentado) confere no aparelho permissões
  solicitadas e a flag `FLAG_ALLOW_BACKUP`.

## Backup e transferência

- `android:allowBackup="false"` + `dataExtractionRules` excluindo todos os
  domínios em `<cloud-backup>` e `<device-transfer>`. A documentação oficial
  informa que em alguns fabricantes `allowBackup="false"` não desliga D2D em
  apps com target 31+.
- `<cross-platform-transfer>` (API 36.1+) exige identificadores de um app iOS
  correspondente; não existe tal app. Os dados do Vault ficarão em
  `noBackupFilesDir`, que a documentação declara excluído de todos os modos
  (ADR 0004).
- Não verificado: comportamento efetivo de D2D no aparelho (exige segundo
  aparelho). Revisar no M14.

## Consequências

- Atualizar AGP para 9.6+ dispensa o alinhamento do KGP pelo plugin Compose.
- O aviso de build "Unable to strip libandroidx.graphics.path.so" vem da
  ausência do NDK padrão do AGP (28.2); só afeta o tamanho do APK.
