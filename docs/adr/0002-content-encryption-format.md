# ADR 0002 — Criptografia e formato dos objetos

**Status:** Proposta — aguarda aprovação antes do M3

## Contexto

Spec 2.3 e 7: AES-256-GCM, nonce nunca reutilizado, DEK aleatória protegida
pelo Keystore, formato versionado com framing, detecção de corrupção e
truncamento, leitura de vídeo em blocos autenticados com seek, sem
criptografia própria.

## Opções

**A. Google Tink — Streaming AEAD `AES-GCM-HKDF` (recomendada)**
Fatos da documentação oficial (developers.google.com/tink, páginas
`streaming-aead`, `wire-format`, `streaming-aead/aes_gcm_hkdf_streaming`):
- Para cada ciphertext, gera salt aleatório (32 bytes em AES-256) e prefixo de
  nonce aleatório de 7 bytes; deriva uma chave por arquivo com HKDF
  (ikm = chave do keyset, salt, info = associated data).
- IV de cada segmento = `NoncePrefix || i (4 bytes) || b`, com `b = 0x01` só
  no último segmento. Segmentos "são vinculados à sua posição e não podem ser
  removidos ou reordenados"; cada segmento é autenticado individualmente.
- Cabeçalho: `len(Header) || Salt || NoncePrefix` (40 bytes em AES-256);
  overhead de 16 bytes (tag GCM) por segmento.
- Tamanho de segmento configurável na chave; até 2^32 segmentos por arquivo.
- Associated data autenticada (não cifrada).
- Biblioteca mantida pelo Google; `tink-android` 1.24.0 no Maven Central.

**B. Formato próprio em blocos com JCA `AES/GCM/NoPadding`**
Sem dependência nova, mas exige projetar nonce, índice, flag de último bloco e
derivação por arquivo. É exatamente o que o Tink já entrega; conflita com a
regra "não implementar criptografia própria".

**C. libsodium `secretstream` (XChaCha20-Poly1305)**
Madura, porém sequencial: não permite seek aleatório. Inadequada para vídeo.

## Decisão proposta (A)

- Um keyset Tink (DEK) com chave Streaming AEAD AES-256-GCM-HKDF para
  conteúdo e miniaturas; tamanho de segmento definido por benchmark no M3/M11
  (ADR 0005).
- Envelope do arquivo (framing, não criptografia):
  `magic "MVLT" (4) | formatVersion (1) | keyId (4, big-endian) | ciphertext Tink`.
- Associated data = `"dev.myvault/v<formatVersion>" | objectKind | objectId`,
  vinculando o ciphertext ao registro: trocar arquivos entre registros falha
  na autenticação.
- Rotação: novas escritas usam a chave primária do keyset; `keyId` no cabeçalho
  seleciona a chave de leitura; chaves antigas permanecem para leitura até
  re-criptografia explícita. `MediaItem.encryptionVersion = formatVersion`.
- Integridade da importação: SHA-256 do texto claro calculado durante a cópia;
  verificação lendo e autenticando o objeto inteiro e comparando o hash. O
  hash, se persistido (detecção de duplicatas), fica em metadado protegido
  (ADR 0004).
- Leitura sempre trata exceção de autenticação como erro (nunca como EOF).

## Pendências de verificação (spike no início do M3)

- Confirmar na API Java do `tink-android` 1.24.0 o canal de decriptação com
  acesso aleatório (`newSeekableDecryptingChannel` ou equivalente); a
  documentação lida não nomeia a API.
- Confirmar que o AAR não adiciona permissões (a verificação de manifesto
  falha o build se adicionar).
- Testes exigidos pela spec 11: vazio, pequeno, grande, aleatório, corrupção,
  truncamento, reordenação/remoção de segmento, chave ausente/errada, versão
  antiga do formato.
