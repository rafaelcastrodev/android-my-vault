# ADR 0005 — Reprodução de vídeo criptografado com seek

**Status:** Aceita (M11, 2026-12-22) — opção A, implementada conforme o
ADR 0016 (decisões D1–D4 aprovadas em 2026-12-22). O tamanho de segmento foi
decidido no M3 (ADR 0008, D3) e não mudou: o Media3 não exigiu outro.

## Contexto

Spec 7 e RF-07: reproduzir com Media3 sem descriptografar o arquivo inteiro,
sem temporário descriptografado, com seek e autenticação por bloco. Um
`CipherInputStream` simples não serve para seek.

## Opções

**A. `DataSource` customizado do Media3 sobre o canal seekable do Tink
(recomendada)**
- `open(dataSpec)`: abre o canal de decriptação com acesso aleatório sobre o
  `FileChannel` do objeto (AAD do ADR 0002), posiciona em
  `dataSpec.position` e retorna o tamanho lógico (texto claro).
- `read()`: lê do canal; o Tink decifra e autentica só os segmentos tocados.
- Falha de autenticação → `IOException` não recuperável, mensagem genérica.
- Sem `CacheDataSource`/`SimpleCache`; buffer só em memória, limitado via
  `DefaultLoadControl` (limite em bytes definido por teste).

**B. Descriptografar para arquivo temporário privado e reproduzir**
Rejeitada pela spec (temporário descriptografado, tempo de abertura
proporcional ao tamanho).

**C. Formato próprio em blocos**
Rejeitada (ADR 0002, opção B).

## Tamanho de segmento

Overhead fixo de 16 bytes por segmento (≈0,024% com 64 KiB; ≈0,0015% com
1 MiB). Segmentos maiores: menos overhead e mais throughput; seek lê e
autentica um segmento inteiro. Candidatos: 64 KiB, 256 KiB, 1 MiB.

O prazo mudou: a escolha foi antecipada para o M3 (ADR 0008, D3), antes de
existir qualquer objeto. Resultado: **64 KiB**. No aparelho, os três
candidatos passam de 250 MiB/s; 64 KiB teve o menor seek (~0,6 ms) e o menor
buffer por stream. O tamanho fica gravado na chave. Se o Media3 exigir outro
no M11, uma chave nova entra por rotação; os arquivos existentes mantêm o
tamanho deles.

## Riscos

- API Java de acesso aleatório do Tink: confirmada no M3
  (`newSeekableDecryptingChannel`). A posição e o tamanho só ficam definidos
  após a primeira leitura; o canal do Vault trata isso (ADR 0008).
- Buffers internos do ExoPlayer/decoder contêm texto claro em memória;
  aceitável pelos não objetivos da spec (aparelho comprometido).
