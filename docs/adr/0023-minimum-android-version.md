# ADR 0023 — Versão mínima do Android

**Status:** Aceita (2026-12-23). O usuário pediu a menor versão possível e
aprovou a API 30 antes de qualquer código. Substitui a linha `minSdk` do
ADR 0001 e limita a D6 do ADR 0019 ao Android 12+. O número 0022 está
reservado ao backup (`docs/plan-backup.md`).

## Contexto

O `minSdk` 33 impedia instalar o app num Xiaomi `M2012K11AG` com Android 11
(API 30, arm64-v8a). O limite inferior foi medido numa cópia do projeto, com
o merge do manifesto e o lint `NewApi`.

## Opções

| `minSdk` | Situação |
|---|---|
| 24 | Menor valor aceito pelas bibliotecas (`androidx.biometric` 1.4.0). Exportar exigiria `WRITE_EXTERNAL_STORAGE`, proibida; sem `ImageDecoder` (28) nem `setUnlockedDeviceRequired` (28) |
| 29 | Sem `MediaStore.createDeleteRequest` (30): a exclusão do original (ADR 0012) teria de ser refeita, com uma confirmação por item |
| **30** | **Escolhida.** Importar, excluir o original e exportar usam as mesmas APIs de antes |

## Decisão

`minSdk` 30; `targetSdk` e `compileSdk` não mudam. Diferenças por versão:

| Proteção | API | Abaixo dela |
|---|---|---|
| `Window.setHideOverlayWindows` (ADR 0019, D6) | 31 | Sem equivalente: no Android 11, outro app com permissão de sobreposição pode desenhar sobre o Vault |
| `setRecentsScreenshotEnabled(false)` (ADR 0009) | 33 | Só `FLAG_SECURE` protege a miniatura em Recentes |
| `RECEIVER_NOT_EXPORTED` (bloqueio ao apagar a tela) | 33 | `ContextCompat.registerReceiver`; `ACTION_SCREEN_OFF` é broadcast protegido |
| `dataExtractionRules` (ADR 0001) | 31 | `fullBackupContent` exclui todos os domínios, além de `allowBackup="false"` |

As chaves do Keystore (PIN e biometria) mantêm os mesmos parâmetros em todas
as versões. Permissões, esquema do banco e formato cifrado não mudam.

## Consequências

- `HIDE_OVERLAY_WINDOWS` continua no manifesto; o Android 11 não a conhece.
  Os dois testes instrumentados da D6 que dependem dela são ignorados abaixo
  da API 31.
- O release continua só com `arm64-v8a`.
- Com `FLAG_SECURE`, o Android 11 recusa o `screencap` e não devolve imagem;
  o Android 17 devolve uma imagem preta. `SecureWindowTest` aceita os dois.

## Resultados (Xiaomi M2012K11AG, Android 11, MIUI 12.5, 2026-12-23)

- `./gradlew spotlessCheck check assembleRelease`: verde, 633 testes JVM.
- Release 1.1.1 (`versionCode` 4) assinado só com o esquema v3, instalado e
  aberto no aparelho.
- Instrumentados: 207 testes, 188 aprovados, 16 ignorados e 3 falhas, todas
  de testes que supunham API 31+ (`KeyInfo.getSecurityLevel` e o `screencap`
  preto). Corrigidos os testes, as classes afetadas passaram.
- O MIUI exige "Instalar via USB" e, para os testes de interface, a permissão
  do app de debug de abrir janelas em segundo plano.
- **Não verificado:** Photo Picker e desbloqueio por biometria (exigem uma
  pessoa), `ScreenOffLockTest` (opcional) no Android 11, e qualquer execução
  no Android 12 e 13.

## Resultados (moto g86 5G, Android 17, 2026-12-23)

- 1.1.1 instalada por cima da 1.1.0 com `install -r`; o app abre.
- Instrumentados: 207 testes, 193 aprovados, 14 ignorados, nenhuma falha. A
  primeira execução do grupo de interface foi interrompida pela queda da
  sessão do `adb` no teste 33 de 69 e repetida inteira.
