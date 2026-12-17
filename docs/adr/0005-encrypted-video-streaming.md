# ADR 0005 — Reprodução de vídeo criptografado com seek

**Status:** Proposta — segue a opção A do ADR 0002 (aceito); revisar antes do M11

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
autentica um segmento inteiro. Candidatos: 64 KiB, 256 KiB, 1 MiB. Escolha por
benchmark no aparelho-alvo (latência de seek, throughput, memória) no início
do M11, antes de existirem vídeos reais no Vault; o tamanho fica gravado na
chave e não muda para arquivos existentes.

## Riscos

- API Java de acesso aleatório do Tink a confirmar no spike do M3 (ADR 0002).
- Buffers internos do ExoPlayer/decoder contêm texto claro em memória;
  aceitável pelos não objetivos da spec (aparelho comprometido).
