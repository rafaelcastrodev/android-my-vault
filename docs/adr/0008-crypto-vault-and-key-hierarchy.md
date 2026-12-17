# ADR 0008 — Cofre criptográfico: formato, hierarquia de chaves e slot de PIN

**Status:** Aceita (M3, 2026-12-17). D1–D5 foram aprovadas antes da
implementação. Durante o M3, com base no benchmark e numa revisão da
construção, foram aprovadas também duas mudanças: o slot de PIN vinculado ao
Keystore por tentativa (D1) e o valor de 600 000 iterações (D4).

## Contexto

O M3 implementa a criptografia antes da importação real. Os ADRs 0002
(formato), 0003 (chaves e PIN), 0004 (chave do banco) e 0005 (tamanho de
segmento) deixaram para este milestone o spike do Tink, a construção concreta
do slot de PIN, a origem da chave do banco, o tamanho de segmento e as
iterações da KDF.

## Spike do Tink (ADR 0002)

| Item | Resultado |
|---|---|
| Versão | `com.google.crypto.tink:tink-android` 1.24.0, a mais recente no `maven-metadata.xml` do Maven Central |
| Artefato | JAR sem `AndroidManifest`, protobuf embutido (`com.google.crypto.tink.shaded.protobuf`), regra R8 própria em `META-INF/proguard/protobuf.pro` |
| Dependências (POM) | `gson` 2.13.2, `jsr305` 3.0.2, `error_prone_annotations` 2.41.0, `annotation-jvm` (resolvido 1.10.0); licença Apache 2.0 em todos os POMs |
| Manifesto mesclado | Sem permissão nova; `verify{Debug,Release}ManifestPrivacy` passa |
| Acesso aleatório | `StreamingAead.newSeekableDecryptingChannel(SeekableByteChannel, byte[])` |
| Configuração | `StreamingAeadConfig2026.get()` em `KeysetHandle.getPrimitive(config, StreamingAead::class.java)`, sem registro global. O `KeysetHandle.Builder` também precisa de `setConfiguration(config)`, e a serialização usa `TinkProtoKeysetFormat.serializeKeyset/parseKeyset(…, config)` (as variantes sem `Configuration` estão deprecadas e falham sem registro global) |

Comportamentos do Tink verificados (experimento JVM e código-fonte 1.24.0),
que a implementação contorna:
- O canal seekable espera o cabeçalho do Tink na posição 0 do canal.
  `OffsetSeekableChannel` oculta os 9 bytes do envelope.
- Com o wrapper de keyset, `position()` devolve −1 antes da primeira leitura
  e `size()` falha até haver uma leitura com dados. O canal do Vault normaliza
  a posição e faz uma sonda de 1 byte na posição 0 quando `size()` é chamado
  antes.
- Toda falha (tag, cabeçalho, truncamento, erro de E/S da origem na primeira
  leitura) vira `IOException("No matching key found…")`. A falha num segmento
  persiste no stream; no canal seekable, só afeta as leituras que tocam aquele
  segmento.

## D1 — Hierarquia de chaves e slot de PIN

```
K_pin (Keystore, HMAC-SHA256, não exportável)
  └─ slot de PIN ── protege ── payload { chave do banco (256 bits) , keyset Tink (DEK) }
                                                   │                      └─ objetos e miniaturas (MVLT)
                                                   └─ SQLCipher (ADR 0007)
```

**Construção aprovada antes do M3:**
`wrap_pin = GCM_{K_pin}(GCM_{PBKDF2(PIN, salt)}(payload))`.

**Problema encontrado na implementação:** a camada externa abre sem o PIN.
Quem executa código como o app chama `K_pin` uma vez, obtém a camada interna
e testa os 10^6 PINs fora do aparelho, sem passar pelo TEE. A premissa do
ADR 0003 ("força bruta exige executar código no próprio aparelho e pagar o
custo da KDF por tentativa") não valia para essa ordem das camadas. Esse
atacante está fora do modelo de ameaça (spec 1.2); mesmo assim, a construção
foi alterada, com aprovação do usuário em 2026-12-17.

**Construção adotada (slot versão 1):**

```
header = "MVKS" | slotVersion (1) = 1 | kdfId (1) = 1 | iterations (4, BE) | salt (16)
K      = HMAC_{K_pin}( "dev.myvault/slot-kek" | PBKDF2-HMAC-SHA256(PIN, salt, iterations, 32 bytes) )
body   = iv (12) | AES-256-GCM_K(payload, aad = header)
tag    = HMAC_{K_pin}( "dev.myvault/slot-mac" | header | body )
arquivo = header | body | tag (32)
```

- Cada tentativa de PIN exige uma operação HMAC no TEE do aparelho. Com só o
  arquivo não há busca offline. No próprio aparelho, cada tentativa custa uma
  derivação PBKDF2 (D4).
- O PIN é validado só pela tag GCM; não há verificador separado.
- `tag` não depende do PIN: separa slot adulterado ou de outro aparelho
  (`SlotCorrupted`) de PIN errado (`InvalidPin`) e é conferida antes da KDF.
  O M4 só deve contar como tentativa um `InvalidPin`.
- Os rótulos têm o mesmo comprimento, então as duas entradas do HMAC nunca
  coincidem. Primitivas: JCA (`PBKDF2WithHmacSHA256`, `AES/GCM/NoPadding`) e
  Keystore (`HmacSHA256`); nenhum algoritmo próprio.
- `K_pin`: `KeyGenParameterSpec(PURPOSE_SIGN)`, 256 bits,
  `setUnlockedDeviceRequired(true)`, sem autenticação de usuário, sem
  StrongBox. Teste no aparelho: `KeyInfo` com nível TEE, `encoded == null`.
- Arquivo: `noBackupFilesDir/vault/keys/pin.slot`. Escrita em
  `pin.slot.tmp` → `fsync` → validação → `rename` (ATOMIC_MOVE) →
  `fsync` do diretório (melhor esforço). A validação relê o arquivo escrito e
  o abre pelas duas camadas reutilizando `K` (sem segunda derivação) antes de
  substituir o slot atual.
- Limites de leitura: versão, `kdfId` e iterações iguais às da versão, tamanho
  entre o mínimo e 64 KiB; iteração forjada é rejeitada antes da KDF.

**API (`core/security`):** `VaultKeyManager.create(pin)`, `unlock(pin)`,
`changePin(atual, novo)` (só reembrulha o payload: novo salt e novo IV, mesma
`K_pin`, mídias intactas) e `rotateContentKey(pin)` (pede o PIN porque
nenhuma chave derivada fica em memória). Tudo em `Dispatchers.IO`, sem log.
`create` recusa sobrescrever um slot existente e substitui uma `K_pin` órfã
(sem slot, não protege nada).

**Chaves abertas:** `UnlockedVaultKeys` guarda o keyset e uma cópia da chave
do banco; `copyDatabaseKey()` entrega uma cópia que o chamador zera;
`close()` zera a chave do banco e descarta o keyset. Os objetos de chave do
Tink são imutáveis e não podem ser sobrescritos (liberação só pelo GC). PIN em
`CharArray` (`Pin`, exatamente 6 dígitos ASCII), zerado por `wipe()`;
`PBEKeySpec.clearPassword()` e `SecretKey.destroy()` (melhor esforço).

**Erros (`VaultKeyException`):** `NotInitialized`, `AlreadyInitialized`,
`InvalidPin`, `SlotCorrupted`, `UnsupportedSlotVersion`, `KeyUnavailable`
(`K_pin` apagada: perda definitiva), `KeystoreFailure` (por exemplo, aparelho
bloqueado). Mensagens fixas, sem causa anexada.

**Ficam para o M4:** UI de PIN, limitação de tentativas, slot biométrico
(`wrap_bio = GCM_{K_bio}(payload)` do ADR 0003, inalterado), `FLAG_SECURE` e a
abertura do banco em runtime.

## D2 — Chave do banco e payload

A chave do banco é independente: 256 bits de `SecureRandom`, guardados no
mesmo payload protegido que o keyset Tink (ADR 0004: "protegida junto com a
DEK", não derivada dela). Formato versionado:

```
payload v1 = payloadVersion (1) = 1 | databaseKey (32) | keysetLength (4, BE) | keyset Tink (protobuf, em claro só dentro do slot)
```

O decoder exige o comprimento exato. Ao abrir, o keyset só é aceito se todas
as chaves forem AES-256-GCM-HKDF-SHA256 Streaming habilitadas e houver uma
primária.

## D3 — Tamanho de segmento (benchmark)

moto g86 5G, 2026-12-17, `SegmentSizeBenchmarkTest`:
- Objeto de 64 MiB em `noBackupFilesDir`. A cifragem inclui o `fsync`
  final; a decifragem lê o arquivo recém-escrito, provavelmente do page cache.
- Leitura de 16 KiB em 200 posições aleatórias num canal aberto.
- "Seek" com canal novo (como o Media3 faz), posicionamento e leitura de
  16 KiB, 100 vezes.
- 3 rodadas por processo, com a ordem dos candidatos alternada e 30 s de pausa
  entre rodadas. Aquecimento descartado. Dois processos separados.

Medianas (processo 1 / processo 2):

| Segmento | Cifragem MiB/s | Decifragem MiB/s | Abertura + `size()` ms | Leitura 16 KiB mediana / p95 ms | Seek 16 KiB mediana / p95 ms |
|---|---|---|---|---|---|
| 64 KiB | 260 / 275 | 305 / 293 | 0,65 / 0,68 | 0,20 / 0,45 · 0,21 / 0,45 | 0,61 / 0,89 · 0,63 / 0,89 |
| 256 KiB | 321 / 311 | 362 / 346 | 1,24 / 1,44 | 0,63 / 1,19 · 0,64 / 1,24 | 1,23 / 1,73 · 1,27 / 1,82 |
| 1 MiB | 344 / 332 | 396 / 401 | 3,02 / 3,54 | 2,19 / 2,79 · 2,23 / 2,88 | 3,40 / 4,25 · 3,55 / 4,26 |

Variação entre rodadas no mesmo processo: até 15% na cifragem e menos de 10%
nos demais valores. Ao contrário do M2, nenhuma rodada destoou.

Memória por stream ou canal (código-fonte do Tink: um buffer de segmento
cifrado e um de texto claro): cerca de 128 KiB, 512 KiB e 2 MiB. O overhead
em disco é de 16 bytes por segmento: 0,024%, 0,006% e 0,0015%.

**Critérios e escolha:**
1. A vazão precisa sobrar para vídeo: um fluxo de 100 Mbit/s exige 12,5 MB/s,
   e os três candidatos passam de 250 MiB/s (mais de 20 vezes).
2. Atendido o critério 1, o desempate é a menor latência de leitura
   aleatória e de seek e o menor buffer por stream (miniaturas abrem muitos
   streams curtos).
3. Os 20–35% de vazão a mais dos segmentos maiores não mudam nada perceptível
   diante do critério 1.

**Decisão: 64 KiB** (`ContentKeyset.DEFAULT_SEGMENT_SIZE_BYTES`). O tamanho
fica gravado na chave. Se o Media3 exigir outro no M11, uma chave nova é
gerada por rotação; os arquivos antigos mantêm o tamanho deles.

## D4 — Iterações do PBKDF2 (benchmark)

moto g86 5G, 2026-12-17, `PinKdfBenchmarkTest`: 3 rodadas com ordem
alternada, 3 derivações por candidato por rodada, 20 s de pausa,
aquecimento descartado.

| Iterações | Mediana ms (9 amostras) | Mín–máx ms |
|---|---|---|
| 600 000 | 2 866 | 2 860–2 871 |
| 800 000 | 3 824 | 3 817–3 839 |
| 1 000 000 | 4 777 | 4 766–4 781 |
| 1 200 000 | 5 732 | 5 717–5 739 |
| 1 500 000 | 7 167 | 7 153–7 175 |

- Neste aparelho, o único provedor de `PBKDF2WithHmacSHA256` é o `BC`
  (Bouncy Castle em Java puro), com cerca de 4,7 µs por iteração. O
  `AndroidOpenSSL` (Conscrypt) não oferece PBKDF2. O alvo de 300–500 ms
  corresponderia a cerca de 64 000–107 000 iterações, abaixo do piso.
- **Decisão (aprovada): 600 000**, o piso. O alvo de tempo não é atingível no
  piso e o piso prevalece. Constante `PinSlot.V1_ITERATIONS`, gravada no
  cabeçalho e conferida na leitura. Uma mudança futura exige nova versão de
  slot.
- Custos do slot no aparelho (Keystore real, duas execuções): criação
  2 970 / 2 924 ms, desbloqueio 2 847–2 923 ms, troca de PIN 5 783 ms (duas
  derivações: abrir e selar).
- Com a biometria do M4, o PIN passa a ser o caminho menos frequente.

## D5 — Associated data

```
aad = len | "dev.myvault/v<formatVersion>" | len | objectKind | len | objectName      (len = 4 bytes BE, campos UTF-8)
objectKind = "content" | "thumbnail"
```

O nome físico (`objectName` ou `thumbnailName`, validado como 32 caracteres
hexadecimais minúsculos) vincula o ciphertext ao arquivo: mover bytes para
outro nome ou tipo falha na autenticação.

## Envelope e leitura (`core/crypto`)

- `"MVLT" | formatVersion (1) = 1 | keyId (4, BE) | ciphertext Tink`. O
  `keyId` é o id da chave no keyset Tink. Cada chave tem seu próprio
  primitivo, então o `keyId` escolhe a chave, sem testar todas.
- `VaultObjectCipher`: cifragem por `OutputStream` e `WritableByteChannel`,
  decifragem por `InputStream`, `ReadableByteChannel` e
  `SeekableByteChannel` (posição e tamanho em texto claro; cada leitura
  autentica só os segmentos que toca). Salt e prefixo de nonce aleatórios por
  ciphertext ficam com o Tink; o app não escolhe nonce.
- Rotação: `ContentKeyset.rotate()` cria uma primária nova e mantém as antigas
  habilitadas para leitura.
- `VaultCryptoException` (estende `IOException`): `InvalidFormat`,
  `UnsupportedVersion`, `KeyNotFound`, `AuthenticationFailed`, `Truncated`.
  Mensagens fixas, sem causa anexada. Falha de autenticação nunca vira fim de
  stream.
  - `Truncated`: corte dentro do envelope ou antes de um ciphertext Tink
    mínimo (9 + 56 bytes). Um corte dentro do corpo não se distingue de
    adulteração e é reportado como `AuthenticationFailed`.
  - Erro de E/S da origem é relançado como ele mesmo, e não como falha de
    autenticação: o wrapper do Tink o mascararia.

## Testes

- JVM (`app/src/test/.../core/crypto`, `.../core/security`), cobrindo os
  casos da spec 11:
  - arquivo vazio, pequeno, grande (48 MiB em fluxo, com SHA-256 e 200
    leituras aleatórias) e bytes aleatórios;
  - corrupção de cada byte;
  - truncamento em cada comprimento e em fronteira de segmento;
  - segmentos trocados, removidos, duplicados ou fora de ordem;
  - AAD trocada (nome e tipo);
  - chave ausente e chave errada com o mesmo `keyId`;
  - versões desconhecidas;
  - salt, prefixo de nonce e ciphertext distintos em 1 000 cifragens;
  - erro de E/S da origem;
  - vetor dourado do formato v1 (`src/test/resources/crypto/`, keyset só de
    teste);
  - slot: PIN errado, cada byte de cabeçalho e de corpo adulterado, iteração
    forjada, versão desconhecida, truncamento, chave de outro aparelho, tag
    forjada com outra chave (o PIN certo falha: a tentativa exige `K_pin`),
    troca de PIN, rotação, `K_pin` ausente, escrita atômica e vetor PBKDF2
    de referência (Python `hashlib`).
  - O Keystore é substituído por uma chave HMAC JCA (`FakeSlotKeyStore`).
- Instrumentados (ZF525JVG7R):
  - `KeystoreVaultKeysTest`: propriedades de `K_pin`, round-trip, PIN errado,
    troca de PIN, rotação, chave apagada, slot de outra chave, vetor PBKDF2
    no provedor da plataforma;
  - `SecretExposureTest`: depois de todos os fluxos, nenhum PIN, chave do
    banco, material de chave Tink (hex, Base64), nome de objeto nem marcador
    do texto claro aparece no logcat do processo nem em arquivo algum do app
    (`dataDir`, caches, diretórios externos do app); no diretório só ficam o
    slot e o objeto cifrado.
- Benchmarks D3 e D4: opt-in (README), pulados na suíte normal.

## Consequências

- Desbloqueio por PIN de cerca de 2,9 s no aparelho-alvo. A UI do M4 precisa
  de indicador de progresso; a derivação roda fora da main thread.
- Rotação e troca de PIN exigem o PIN atual. No M4, o slot biométrico também
  precisará ser reembrulhado nessas operações.
- O build de release ainda não exercita o Tink em runtime: nenhum código de
  produção o chama até o M4, e o R8 o remove. Verificar o release minificado
  quando o M4 integrar (revisão do M14).
- Material de chave do Tink e buffers de texto claro do Tink na heap não
  podem ser apagados de forma determinística (spec 2.5, melhor esforço).
