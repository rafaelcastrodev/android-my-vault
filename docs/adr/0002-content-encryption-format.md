# ADR 0002 — Criptografia e formato dos objetos

**Status:** Aceita (2026-12-17) — opção A; implementada no M3 com os
ajustes do ADR 0008 (AAD pelo nome físico, segmento de 64 KiB)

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

## Decisão (A)

- Um keyset Tink (DEK) com chave Streaming AEAD AES-256-GCM-HKDF para
  conteúdo e miniaturas. Tamanho de segmento: 64 KiB, definido por benchmark
  no M3 (ADR 0008, D3).
- Envelope do arquivo (framing, não criptografia):
  `magic "MVLT" (4) | formatVersion (1) | keyId (4, big-endian) | ciphertext Tink`.
- Associated data = `"dev.myvault/v<formatVersion>" | objectKind | objectName`,
  com cada campo prefixado pelo comprimento (ADR 0008, D5). O texto original
  usava `objectId`; o M3 adotou o nome físico (`objectName` ou
  `thumbnailName`), que é o que fica gravado no arquivo. Mover bytes para
  outro arquivo ou tipo falha na autenticação.
- Rotação: novas escritas usam a chave primária do keyset; `keyId` no cabeçalho
  seleciona a chave de leitura; chaves antigas permanecem para leitura até
  re-criptografia explícita. `MediaItem.encryptionVersion = formatVersion`.
- Integridade da importação: SHA-256 do texto claro calculado durante a cópia;
  verificação lendo e autenticando o objeto inteiro e comparando o hash. O
  hash, se persistido (detecção de duplicatas), fica em metadado protegido
  (ADR 0004).
- Leitura sempre trata exceção de autenticação como erro (nunca como EOF).

## Pendências de verificação (resolvidas no M3, ADR 0008)

- Canal com acesso aleatório: `StreamingAead.newSeekableDecryptingChannel`
  existe no `tink-android` 1.24.0.
- Sem permissões: o artefato é um JAR sem manifesto; o manifesto mesclado não
  mudou.
- Testes da spec 11: implementados (JVM e aparelho), incluindo o vetor
  dourado do formato v1.
