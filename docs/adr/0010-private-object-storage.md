# ADR 0010 — Armazenamento privado e gerenciador de objetos cifrados

**Status:** Aceita (M5, 2026-12-17). D1–D3 foram aprovadas antes da
implementação; D4 foi aprovada ao fim do M5, depois de identificado o risco
do banco recriado vazio. As escolhas listadas em "Escolhas de implementação" derivam
delas e não mudam nenhuma decisão aprovada.

## Contexto

O ADR 0004 fixou o layout (`noBackupFilesDir/vault/{objects,thumbs,tmp,keys}`),
o nome físico de 128 bits em hex e o padrão de escrita temporário → `fsync` →
validação → `ATOMIC_MOVE`. O ADR 0008 entregou o envelope `MVLT` com a
associated data vinculada ao nome físico e ao tipo. Faltavam a validação
concreta da escrita, a política de espaço livre e a limpeza de órfãos.

## D1 — Escrita e validação

```
reserve(kind) ─ nome aleatório marcado ativo
write: espaço (D2) → tmp/<nome> (cifra + SHA-256 e tamanho do texto claro) → fsync
       → releitura com decifragem completa, comparando SHA-256 e tamanho
       → ATOMIC_MOVE para objects/<nome> ou thumbs/<nome> → fsync do diretório
       → StoredObject(kind, nome, tamanho, SHA-256)
```

- O SHA-256 devolvido é o do texto claro; o M6 o persiste (migração prevista
  no ADR 0007).
- Qualquer falha ou cancelamento antes do `rename` apaga o temporário. Uma
  escrita interrompida (processo morto) deixa só `tmp/<nome>`, que nunca
  autentica (falta o segmento final) e é removido pela manutenção (D3).
- **Limite:** a releitura logo após o `fsync` provavelmente vem do page
  cache, não da mídia. Ela prova que o ciphertext gravado é o produzido e que
  decifra no texto claro lido da origem, mas não detecta um defeito físico que
  só apareça depois. A leitura do M6 em diante autentica cada segmento de
  novo.

## D2 — Espaço livre

- Tamanho conhecido: `VaultObjectCipher.ciphertextSizeUpperBound(n)` (envelope
  9 + cabeçalho Tink 40 + n + 16 por segmento, com a chave primária; excede o
  exato em no máximo 16 bytes, testado nas fronteiras de segmento) mais a
  reserva fixa de 64 MiB.
- Comparação: se `File.usableSpace` já cobre o necessário, nada a fazer. Senão,
  se `StorageManager.getAllocatableBytes(getUuidForPath(vault))` cobre,
  `allocateBytes(uuid, n)` pede ao sistema que limpe cache alheio. Senão,
  `StorageFull` antes de criar qualquer arquivo. `allocateBytes` que falha
  também é `StorageFull`; falha ao consultar o volume é `Io`.
- Tamanho desconhecido: só a reserva.
- ENOSPC (ou EDQUOT) durante a escrita: `StorageFull`, temporário apagado. O
  classificador procura `ErrnoException` na cadeia de causas da
  `IOException`; o texto da mensagem não é usado.
- Nenhuma permissão nova: `allocateBytes` sem `ALLOCATE_AGGRESSIVE` só limpa
  caches que o sistema gerencia.

## D3 — Manutenção de órfãos

Uma vez por processo, depois do primeiro desbloqueio, no escopo da aplicação
e em `Dispatchers.IO` (`UnlockMaintenance` + `ObjectReconciler`). Cada bloqueio
cancela a passada; o próximo desbloqueio a recomeça até uma terminar.

1. Decidir, lendo o banco:
   - entradas de `tmp/` fora do registro de escritas ativas;
   - entradas de `objects/` e `thumbs/` com nome inválido ou que não sejam
     arquivo regular;
   - nomes válidos sem referência em `media_items` (`objectName` ou
     `thumbnailName`, conforme o diretório), consultados em lotes de 500.
2. Marcar `ERROR` as linhas `READY` cujo objeto de conteúdo não existe
   (varredura por `id` em páginas de 500). Miniatura ausente fica para o M8
   (**resolvido no ADR 0013:** regenerada sob demanda pelo carregador de
   imagens, não pela manutenção).
3. Apagar o que o passo 1 escolheu.

- Erro de banco nos passos 1–2 aborta a passada antes de qualquer exclusão.
- Um nome continua ativo até o chamador liberar a reserva, depois da
  transação que grava a linha.
- Derivadas aprovadas: diretórios planos; `File.delete` sem sobrescrita
  (spec 2.2, risco 7); cancelar a escrita apaga o temporário; abortar uma
  escrita em andamento quando o app bloqueia é decisão do M6.

## D4 — Salvaguarda com `media_items` vazio

**Problema:** com o slot presente e `vault.db` ausente (removido por fora do
app), o desbloqueio cria um banco novo e vazio (ADR 0009, D6). Sem
salvaguarda, a manutenção apagaria todos os objetos como órfãos, embora eles
continuem decifráveis com o keyset.

Opções apresentadas: (A) não apagar órfãos de nome válido quando
`media_items` está vazio; (B) tratar slot presente sem banco como
irrecuperável, sem criar banco novo (muda o ADR 0009, D6); (C) só documentar.

**Decisão (A, aprovada):**
- Se a passada encontra objetos de nome válido sem referência e
  `media_items` não tem nenhuma linha (`SELECT EXISTS(SELECT 1 FROM
  media_items)`, consultado depois da listagem), eles são mantidos e contados
  em `Report.orphansRetained`.
- Temporários e nomes inválidos continuam sendo apagados: não são objetos
  recuperáveis.
- **Limite:** a salvaguarda vale só enquanto a tabela está vazia. No cenário
  do banco recriado, a primeira importação libera a exclusão na passada do
  processo seguinte. Ela evita a perda silenciosa no primeiro desbloqueio, mas
  não recupera os objetos; um fluxo de recuperação não está no escopo.
- Efeito colateral: um órfão real com a tabela vazia (por exemplo, a primeira
  importação morta entre o `rename` e a transação) fica até existir o
  primeiro registro.

## Escolhas de implementação

- **Proteção por varredura (`ActiveObjectNames.Scan`):** todo nome ativo no
  início da passada, ou adquirido durante ela, fica protegido até o fim, mesmo
  se liberado no meio. Sem isso, uma escrita que termina durante a passada
  (linha gravada depois da consulta e reserva liberada antes da exclusão) seria
  apagada como órfã. Um nome liberado antes do início teve a transação
  confirmada antes, então a consulta já o enxerga.
- **Ordem marcar → apagar:** os passos 2 e 3 são independentes (só se apagam
  nomes sem referência). Marcar antes garante que qualquer erro de banco deixe
  o disco intacto.
- **Diretórios lidos por stream** (`Files.newDirectoryStream`), em lotes de
  500; só os candidatos à exclusão ficam em memória.
- **Links e subdiretórios** em `objects/`, `thumbs/` e `tmp/` contam como nome
  inválido. A exclusão remove o link, nunca o alvo, e percorre subdiretórios
  sem seguir links.
- **Falha da passada** (banco fechado, erro de E/S) não a conclui: ela roda de
  novo no próximo desbloqueio do mesmo processo.
- **Destino existente nunca é substituído:** `rename(2)` sobrescreveria; a
  escrita recusa com `Io` se `tmp/<nome>` ou o destino já existirem.
- **Erros sem causa e com mensagem fixa** (`StorageFull`, `ObjectMissing`,
  `ValidationFailed`, `Io`): as `IOException` da plataforma trazem caminhos,
  que revelam nomes físicos. Erros da origem lançados pelo `writer` do
  chamador passam inalterados, para o M6 distinguir origem de armazenamento.
  Corrupção na leitura continua como `VaultCryptoException`.
- **`fsync` de diretório** por `FileChannel.force` no diretório, melhor
  esforço como em `AtomicFiles`; verificado no aparelho (funciona no sistema de
  arquivos do app).
- **Relatório** só com contagens; nada é registrado em log.

## API (`core/storage`, `data/media`)

| Tipo | Papel |
|---|---|
| `VaultStorageLayout` | diretórios e validação de nome (`[0-9a-f]{32}`) |
| `VaultObjectStore` | `reserve`, `write` (lambda ou `InputStream`), `openInputStream`, `openSeekableChannel`, `verify`, `exists`, `delete` |
| `ObjectReservation` | nome ativo até `close()` |
| `SpacePolicy`, `SpaceProbe`, `StorageManagerSpaceProbe` | D2 |
| `StorageErrorClassifier`, `ErrnoStorageErrorClassifier` | ENOSPC/EDQUOT |
| `ActiveObjectNames` | registro de escritas ativas e proteção por varredura |
| `FileSync` | `fsync` de diretório |
| `ObjectReconciler`, `RoomObjectReferences` | D3 |
| `UnlockMaintenance` (`core/session`) | uma passada por processo, cancelada no bloqueio; `requestPass()` re-arma (M13, ADR 0018) |

`MediaItemDao` ganhou `existingObjectNames`, `existingThumbnailNames`,
`objectRowsAfter`, `hasAny` e `updateStatus`. O esquema não mudou (v1).

## Testes

- JVM: escrita e leitura (stream e seekable), objeto vazio e de 2 MiB em
  fluxo, miniatura em `thumbs/` vinculada ao tipo, texto claro ausente no
  arquivo, espaço insuficiente antes de gravar, `allocateBytes` só quando
  necessário, ENOSPC e erro de E/S no meio da escrita, falha da origem,
  temporário adulterado (`ValidationFailed`), cancelamento, objeto ausente,
  corrupção e truncamento na leitura, reserva, destino existente, exclusão,
  nome inválido; política de espaço; registro de nomes e proteção por
  varredura; limite de tamanho cifrado; reconciliador com fakes (todas as
  categorias, erro de banco nas consultas e na marcação sem exclusão,
  cancelamento, lotes de 500, escrita que termina durante a passada, links);
  `UnlockMaintenance` (uma vez, cancelamento e retomada, falha, bloqueio e
  desbloqueio conflacionados); D4 (tabela vazia mantém objetos e limpa
  temporários e nomes inválidos; o primeiro registro libera a exclusão).
- Instrumentados (ZF525JVG7R): `StorageManager` real, classificador com
  `ErrnoException` construída, ENOSPC no meio da escrita com o classificador
  real, `fsync` de diretório, escrita de 3 MiB com a política real;
  privacidade (objetos em `noBackupFilesDir/vault` comparando a árvore de
  arquivos do app antes e depois, nenhum arquivo do app com o texto claro,
  nenhum item no MediaStore, `tmp/` vazio); reconciliador com o SQLCipher
  real (escrita interrompida, todas as categorias, 1 100 linhas, banco
  vazio mantém objetos, banco fechado sem exclusão); manutenção ligada ao
  `AppContainer` após o desbloqueio por PIN, uma vez por processo, com e sem
  registros no banco do Vault real.

## Consequências

- O M6 deve reservar os nomes no `VaultObjectStore` e passá-los ao registro:
  hoje `RoomMediaRepository.add` ainda gera os próprios nomes (M2). Também
  persiste o SHA-256 (migração) e decide o que acontece com uma escrita em
  andamento quando o app bloqueia. **Feito no M6 (ADR 0011):** o importador
  reserva conteúdo e miniatura, o repositório grava esses nomes e o SHA-256
  (esquema v2), e o bloqueio cancela a escrita (temporário apagado, objetos
  já renomeados e sem linha apagados pelo importador).
- `write` ganhou no M6 um `WriteProgress` opcional (bytes de texto claro
  cifrados e depois validados), usado no progresso da importação; o formato e
  a validação não mudaram.
- Banco recriado vazio: tratado pela D4 enquanto a tabela estiver vazia.
- M8 (ADR 0013): a regeneração de miniaturas grava pelo `write` com
  validação, sob uma reserva que protege o nome novo da manutenção até a
  troca condicional de `thumbnailName` no banco; o arquivo antigo é apagado
  com `delete`. Nenhuma mudança no store nem no formato.
- Exclusão de mídia pela UI e exibição de erros de armazenamento: M13.
  **Feito no M13 (ADR 0018):** a exclusão apaga as linhas numa transação e
  depois os arquivos com `delete` (sem sobrescrita, D3); falha ao apagar
  fica para esta manutenção, que a `UnlockMaintenance.requestPass()` re-arma
  para o próximo desbloqueio. A D4 continua valendo: um crash entre o commit
  e o apagamento, com a tabela vazia depois, deixa o resíduo cifrado até
  existir um registro. Erros aparecem como mensagens genéricas na snackbar.
