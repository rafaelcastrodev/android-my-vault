# ADR 0003 — Hierarquia de chaves, PIN e biometria

**Status:** Aceita (2026-12-17) — opção B, PBKDF2, PIN de exatamente 6 dígitos.
Construção do slot de PIN alterada no M3 pelo ADR 0008 (D1): `K_pin` passa a
ser uma chave HMAC do Keystore que participa de cada tentativa. Slot
biométrico, limitação de tentativas e invalidação detalhados no M4 pelo
ADR 0009 (D4, D5), sem mudar a opção escolhida.

## Contexto

Spec 2.3/2.4: DEK protegida por chave do Android Keystore; PIN nunca usado
diretamente como chave; biometria deve liberar uma operação criptográfica do
Keystore; sem recuperação; limitação progressiva de tentativas.

Aparelho-alvo (medido via adb): Keystore em hardware (TEE), **sem StrongBox**;
impressão digital `BIOMETRIC_STRONG`; face `BIOMETRIC_CONVENIENCE` (não pode
autorizar chaves do Keystore).

## Opções

**A. Keyset embrulhado só pelo Keystore; PIN como portão lógico**
Simples. O PIN não participa da criptografia: qualquer código executando como
o app (exploit/root) decifra sem o PIN.

**B. Envelope com dois slots independentes (recomendada)**
- `K_pin` (Keystore, sem autenticação de usuário,
  `setUnlockedDeviceRequired(true)`).
- Slot PIN (texto original): `wrap_pin = GCM_{K_pin}( GCM_{KDF(PIN, salt)}(DEK) )`.
  **Substituído no M3 (ADR 0008, D1):** nesse aninhamento, a camada externa
  abre sem PIN e a interna pode ser atacada fora do aparelho. Construção
  adotada: `K = HMAC_{K_pin}(KDF(PIN, salt))`, `slot = GCM_K(payload)` e
  uma tag HMAC de `K_pin`, independente do PIN, sobre o arquivo. O PIN
  continua validado só pela tag GCM; não há verificador separado.
- `K_bio` (Keystore, AES-256-GCM, `setUserAuthenticationParameters(0,
  AUTH_BIOMETRIC_STRONG)`, `setInvalidatedByBiometricEnrollment(true)`,
  `setUnlockedDeviceRequired(true)`), usado via `BiometricPrompt` +
  `CryptoObject`. Slot bio: `wrap_bio = GCM_{K_bio}(DEK)`.
  **Concretizado no M4 (ADR 0009, D5):** `bio.slot = "MVKB" | versão | iv |
  GCM_{K_bio}(payload v1)`, com aad = cabeçalho; o payload é o mesmo do slot
  de PIN (chave do banco + keyset). Ativação no primeiro acesso só com a
  digital; em Configurações, PIN atual + digital; desativação sem PIN.
- Biometria alterada/removida → `KeyPermanentlyInvalidatedException` → slot
  bio descartado, desbloqueio só por PIN, oferta para reabilitar.
  **M4:** detectada ao abrir a tela de bloqueio, com aviso único; a
  reativação é feita em Configurações. `changePin` mantém o slot bio;
  `rotateContentKey` o apaga.
- Trocar PIN = desembrulhar e reembrulhar a DEK; mídias não são recriptografadas.
- Ataque de força bruta ao PIN exige executar código no próprio aparelho
  (`K_pin` não é exportável) e pagar o custo da KDF por tentativa. Isso vale
  para a construção do ADR 0008, em que cada tentativa usa `K_pin`; não valia
  para o aninhamento original.

**C. Credencial do aparelho (tela de bloqueio) no lugar do PIN do app**
`AUTH_DEVICE_CREDENTIAL | AUTH_BIOMETRIC_STRONG`: limitação de tentativas
imposta em hardware (Gatekeeper). Mais forte contra força bruta, mas contraria
RF-01 (PIN próprio do app) e compartilha o segredo com a tela de bloqueio.

## KDF do PIN (dentro da opção B)

| Opção | Prós | Contras |
|---|---|---|
| PBKDF2-HMAC-SHA256 (JCA da plataforma) — **recomendada** | Sem dependência; iterações calibradas no aparelho (alvo ~300–500 ms) | Não é memory-hard |
| Argon2id (Bouncy Castle ou lib nativa) | Memory-hard, preferido pela OWASP | Dependência extra; ganho limitado porque o ataque já está preso ao TEE do aparelho |

Parâmetros (algoritmo, iterações, salt de 16 bytes) versionados no cabeçalho
do slot. Medido no M3 (ADR 0008, D4): no aparelho-alvo o PBKDF2 só existe no
provedor Bouncy Castle (Java puro), e 600 000 iterações custam cerca de
2,9 s; o alvo de 300–500 ms fica abaixo do piso OWASP. Valor aprovado:
600 000.

## Política

- PIN numérico de **exatamente 6 dígitos** (decisão do usuário; sem senha
  alfanumérica nem comprimento variável). Espaço de 10^6 combinações: o custo da
  KDF por tentativa e a vinculação ao Keystore do aparelho são a defesa contra
  força bruta.
- Atraso progressivo após 5 erros (30 s, dobrando até 1 h), contador persistido
  em armazenamento privado. Documentado que não impede ataque offline com root.
  **M4 (ADR 0009, D4):** `keys/attempts.state`, incrementado e gravado antes
  da PBKDF2. Só `InvalidPin` conta. Sucesso por PIN ou biometria zera. O tempo
  é medido com `elapsedRealtime` + `BOOT_COUNT`; depois de um reinício, o
  atraso recomeça completo. A biometria segue disponível durante o atraso.
- Sem apagamento automático após N tentativas (risco de perda acidental; não
  pedido na spec).
- DEK desembrulhada só em memória enquanto desbloqueado; descartada (melhor
  esforço) ao bloquear.
- Perda de `K_pin` (reset de fábrica, limpeza de dados, falha do Keystore) =
  perda definitiva do Vault. Informado no primeiro acesso (RF-01).

## Decisão

- Opção B (slots PIN e biometria).
- KDF: PBKDF2-HMAC-SHA256 da plataforma, 600 000 iterações (piso; ADR 0008).
- PIN de exatamente 6 dígitos.
- Atraso progressivo conforme a política acima; sem apagamento automático.
