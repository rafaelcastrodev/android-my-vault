# ADR 0013 — Miniaturas e carregamento de imagens

**Status:** Aceita (M8, 2026-12-18). D1–D8 foram aprovadas antes da
implementação, todas na opção recomendada. As "Escolhas de implementação"
derivam delas e não mudam nenhuma decisão aprovada.

## Contexto

O M6 gera a miniatura (WebP, 512 px) na importação e a cifra em `thumbs/`
(ADR 0011, D1); a prévia do resultado decifrava e decodificava à mão no
`ImportViewModel`. Faltavam: uma biblioteca de imagens sem cache em disco
desprotegido, um cache de memória limitado, a recusa de pedidos com o Vault
bloqueado e a regeneração de miniaturas ausentes ou corrompidas a partir da
cópia cifrada (spec RF-09). A grade da galeria é do M9.

Fatos verificados antes das decisões (Maven Central e sources do Coil
3.7.0): 3.7.0 é a versão estável atual (`io.coil-kt.coil3`); o AAR do
`coil-core-android` não declara permissões; `coil-compose` puxa o artefato
`coil`, que traz o carregador global, e `coil-compose-core` não;
`ImageLoader.Builder.build()` usa `singletonDiskCache()` (em `cacheDir`) a
menos que `diskCache(null)`; o cache de memória padrão usa 20% da classe de
memória; existe `serviceLoaderEnabled(false)`.

## D1 — Biblioteca

Coil 3.7.0, só `coil-core` e `coil-compose-core` (sem o artefato `coil`,
sem `coil-network-*`). Um `ImageLoader` próprio (`VaultImageLoader`), criado
no `AppContainer` e passado explicitamente da `MainActivity` até as telas
(`VaultApp` → `VaultNavHost` → `GalleryRoute` → `ImportDialogs`). Dependências
transitivas novas: okio 3.18.2, exifinterface 1.4.2,
`org.jetbrains.compose.foundation` 1.13.0 (as demais já existiam). O
manifesto mesclado de release ficou idêntico ao anterior (comparado por
`diff`); a verificação de permissões do build continua passando.

## D2 — Sem cache em disco

`diskCache(null)`, `diskCachePolicy(DISABLED)`, `networkCachePolicy(DISABLED)`,
`serviceLoaderEnabled(false)` e `logger(null)`. O `thumbs/` cifrado é o
cache persistente. `VaultImageLoaderTest` confere `imageLoader.diskCache ==
null` e que `cacheDir` e `codeCacheDir` não ganham nem mudam arquivos depois
de carregar miniaturas.

## D3 — Cache de memória

- Só referências fortes, `min(15% da classe de memória, 48 MiB)`
  (`VaultImageLoader.memoryCacheBytes`). No aparelho de referência o teto de
  48 MiB vale (50 331 648 bytes).
- A decodificação é feita no tamanho pedido pela tela, nunca acima de
  512 px: a imagem cobre a caixa pedida, sem ampliar.
- `VaultApplication.onTrimMemory` limpa o cache em qualquer nível.
- Bitmaps de hardware entram no limite pelo `allocationByteCount` (o teste
  no aparelho confere tamanho > 0 depois de carregar).

## D4 — Escopo e sessão

- Um carregador para o app inteiro.
- O cache é limpo a cada bloqueio: o `VaultImageLoader` observa
  `VaultSession.generations`.
- O interceptor da sessão recusa pedidos com o Vault bloqueado
  (`ThumbnailUnavailableException.Locked`) e qualquer dado que não seja
  `ThumbnailRef`, antes de qualquer fetcher ou decodificador do Coil.
- Resultado de sessão anterior: o carregador confere a geração antes e
  depois; se mudou, o interceptor remove a entrada do cache e devolve erro.
  As chaves do cache levam a geração, então uma entrada antiga nunca é
  servida, mesmo na janela entre a gravação e a limpeza.

## D5 — Fetcher próprio

`ThumbnailFetcher` (Coil) → `ThumbnailLoader.load`:

```
sessão desbloqueada? geração G
thumbs/<nome> → canal seekable decifrado → tamanho do texto claro
  > 4 MiB ou vazio → quebrada (D6)
ByteArray do tamanho exato ← leitura completa (autentica todos os segmentos)
ImageDecoder(ByteBuffer do array) no tamanho pedido → Bitmap
array zerado (finally)
geração ainda G? → ImageFetchResult(bitmap, isSampled = true)
```

- Nenhum texto claro passa pelos buffers do okio nem pelos decodificadores
  do Coil: o Coil recebe um bitmap pronto (`ImageFetchResult`), não um
  `SourceFetchResult`.
- Bitmaps de hardware são permitidos quando o pedido permite
  (`Options.bitmapConfig == HARDWARE` → `ALLOCATOR_DEFAULT`).
- **Limite:** os buffers internos do Tink (um segmento de 64 KiB) e do
  decodificador nativo não são zeráveis pelo app; ficam em memória do
  processo até serem reaproveitados. Nenhum vai para disco.

## D6 — Regeneração sob demanda

Disparada pelo carregador quando a miniatura está ausente
(`ObjectMissing`), não autentica (`VaultCryptoException`), não decodifica,
passa de 4 MiB, tem nome inválido ou `thumbnailName` é nulo.
`StorageException.Io` (por exemplo, permissão negada) é transitória: não
regenera.

`ThumbnailRepair`:

1. Um `Mutex` global: no máximo uma por vez, o que também garante uma por
   item. Quem esperou relê o banco e recebe o nome novo sem regenerar.
2. Relê o item. Se o `thumbnailName` atual não é nulo e difere do que falhou
   (já regenerado, ou o pedido tinha um nome velho), devolve o atual.
3. Decifra o conteúdo por canal seekable e gera o WebP (D7) em memória.
4. `VaultObjectStore.write` com nome novo e validação completa (ADR 0010,
   D1); o array do WebP é zerado.
5. Se a sessão mudou, apaga o objeto novo e desiste.
6. `UPDATE media_items SET thumbnailName = :novo WHERE id = :id AND
   thumbnailName IS :antigo` (`MediaItemDao.replaceThumbnailName`, sem
   migração). Se não mudou nenhuma linha (item apagado ou miniatura trocada
   por outro), apaga o objeto novo e devolve o valor atual, se houver.
7. Apaga o arquivo antigo.

Falhas permanentes (conteúdo ausente ou corrompido, nenhum quadro ou imagem
decodificável, WebP vazio ou maior que 4 MiB) ficam num conjunto em memória
até o fim do processo; o item mostra o ícone de erro sem nova tentativa.
Bloqueio, cancelamento e erros transitórios de armazenamento não entram no
conjunto. A reserva do nome novo protege o objeto da manutenção de órfãos até
a troca no banco; se a troca lançar exceção, o objeto fica para a manutenção
(ADR 0010, D3), como na importação (ADR 0011).

## D7 — Fonte da regeneração

Validado no aparelho antes do restante (`EncryptedThumbnailRendererTest`,
4/4 no moto g86 5G, Android 17); a alternativa com `BitmapFactory` não foi
necessária.

- **Imagem:** `ImageDecoder.createSource(Callable<AssetFileDescriptor>)` com
  um descritor de `StorageManager.openProxyFileDescriptor(MODE_READ_ONLY)`.
  As leituras do descritor chegam a um `ProxyFileDescriptorCallback` numa
  `HandlerThread` própria e são servidas do canal seekable decifrado; erros
  viram `EIO`. O decodificador vê um arquivo com acesso aleatório, aplica a
  orientação EXIF e trata HEIF. O descritor é um ponto FUSE do sistema
  (appfuse), sem arquivo no disco. Testado: JPEG 1600×1200 com
  `ORIENTATION_ROTATE_90` → 384×512; JPEG 4000×3000 → 512×384.
- **Vídeo:** `MediaMetadataRetriever.setDataSource(MediaDataSource)` sobre o
  mesmo canal (acesso sincronizado), quadro representativo em até 512 px,
  como na importação.
- Mesmo WebP 512 px, qualidade 80, da importação (`ThumbnailBitmaps`,
  compartilhado com `AndroidThumbnailGenerator`).

## D8 — Sem grade na galeria

- A peça `VaultThumbnail` (`core/designsystem/component`) substitui a
  prévia do diálogo de resultado: placeholder neutro enquanto carrega, ícone
  de erro na falha, altura fixa de 200 dp. A decodificação manual saiu do
  `ImportViewModel`; o estado da tela expõe só `ThumbnailRef`.
- `ImportResult.Imported`/`AlreadyInVault` ganharam `itemId`; o gateway
  perdeu `readThumbnail`. Um item importado sem miniatura também tem
  `ThumbnailRef` (nome nulo), então a prévia tenta regenerar.
- A rolagem foi validada numa grade só de teste (`ThumbnailGridScrollTest`).
  A galeria continua sem grade até o M9.

## Escolhas de implementação

- **`ThumbnailRef(itemId, kind, thumbnailName)`** (`domain/model`), com
  `toString` sem identificadores. Chave do cache:
  `thumbnail:<geração>:<itemId>:<thumbnailName>` (só em memória; sem logger).
- **Carregador genérico** (`ThumbnailLoader<T>`, `ThumbnailDecoder<T>`): a
  lógica de sessão, limites, zeragem e regeneração é testada na JVM com um
  decodificador falso; o `BitmapThumbnailDecoder` usa `ImageDecoder`.
- **Interceptor antes do motor do Coil:** recusa dados que não sejam
  `ThumbnailRef`, então os fetchers e decodificadores padrão do `coil-core`
  (arquivo, URI, recurso) nunca rodam neste carregador.
- **Contextos:** fetcher e decoder em `Dispatchers.IO`; o carregador também
  troca para IO. Nada de decifragem ou decodificação na thread principal
  (verificado no aparelho).
- **Ao sair da tela:** o `AsyncImage` cancela o pedido quando o item sai da
  composição; o bitmap fica só no cache limitado.
- **Pacote `data/thumbnail`** para carregador, regeneração, renderizador e
  adaptadores do Coil; `ThumbnailBitmaps` em `data/media`, ao lado do gerador
  da importação.

## API

| Tipo | Papel |
|---|---|
| `ThumbnailRef` (`domain/model`) | pedido da UI |
| `VaultImageLoader` (`data/thumbnail`) | `ImageLoader`, cache, interceptor, keyer, fetcher; `clearMemory`, `onTrimMemory` |
| `ThumbnailLoader`, `ThumbnailDecoder`, `ThumbnailTarget`, `BitmapThumbnailDecoder` | D5 |
| `ThumbnailUnavailableException` (`Locked`, `Unrecoverable`, `Transient`) | falhas sem nomes |
| `ThumbnailRepair`, `ThumbnailRepairer` | D6 |
| `ThumbnailRenderer`, `EncryptedThumbnailRenderer` | D7 |
| `ThumbnailBitmaps` (`data/media`) | decodificação, quadro e WebP compartilhados |
| `VaultThumbnail` (`core/designsystem/component`) | D8 |

`MediaItemDao.replaceThumbnailName` e `MediaRepository.replaceThumbnail`
foram adicionados. Esquema (v2) e formato cifrado (v1) não mudaram.

## Testes

- JVM: `ThumbnailLoaderTest` (miniatura carregada e array do tamanho exato
  zerado, tamanho limitado a 512, recusa bloqueado, bloqueio durante a carga
  descarta, ausente/corrompida/não decodificável/nome nulo/nome inválido
  regeneradas, maior que 4 MiB sem decifrar num array, regeneração que falha,
  erro de armazenamento transitório sem regenerar); `ThumbnailRepairTest`
  (troca e apagamento do antigo, item sem miniatura, nome velho sem
  regenerar, falhas lembradas, conteúdo ausente ou corrompido, resultado
  grande demais, uma por vez e uma por item com 12 pedidos concorrentes,
  item apagado e linha trocada no meio, bloqueado e bloqueio no meio sem
  lembrar, erro transitório sem lembrar); `MemoryCachePolicyTest`;
  `ImportViewModelTest` com a referência da miniatura.
- Instrumentados (ZF525JVG7R): `EncryptedThumbnailRendererTest` (D7);
  `VaultImageLoaderTest` com o container real (sem arquivos em
  `cacheDir`/`codeCacheDir`, política do cache, bloqueio limpa e recusa,
  só `ThumbnailRef`, regeneração de miniatura ausente e corrompida de foto e
  de vídeo com o SQLCipher real); `ThumbnailGridScrollTest`;
  `OriginalDeletionFlowTest` confere a prévia carregada no diálogo real.

### Medição: rolagem

moto g86 5G, 2026-12-18, `ThumbnailGridScrollTest`: 200 miniaturas WebP
512×384 cifradas de verdade, grade de 4 colunas, rolagem até o fim em passos
de 12 itens e de volta, esperando cada passo carregar.

| Cache | Decodificações | Pico do cache | Na thread principal |
|---|---|---|---|
| política (48 MiB = 50 331 648 B) | 306 | 50 244 480 B | 0 |
| 2 MiB (2 097 152 B) | 364 | 2 030 080 B | 0 |

Ida e volta em ~5,8 s com o cache da política, incluindo as esperas. A
grade com 2 MiB recarrega o que volta à tela (despejo efetivo).

### Teste manual (Photo Picker real)

Executado pelo usuário no moto g86 5G em 2026-12-18, com sucesso: foto e
vídeo importados pelo picker com a miniatura na prévia do resultado. Depois,
a miniatura da foto foi apagada e 8 bytes da do vídeo foram zerados por
`adb run-as`; o app foi para segundo plano e voltou (bloqueio, cache limpo).
Ao reimportar cada mídia ("Já estava no Vault"), a prévia apareceu sem ícone
de erro; `thumbs/` passou a ter dois nomes novos (mesmos tamanhos dos
originais), os antigos foram apagados, `objects/` não mudou, `tmp/` ficou
vazio e o logcat do processo não teve nomes físicos nem exceções.

## Consequências

- O M9 usa `VaultThumbnail` com `MediaItem.thumbnail` na grade paginada.
- Itens com miniatura irrecuperável mostram o ícone de erro até o processo
  reiniciar, quando a regeneração é tentada de novo.
- A manutenção de órfãos (ADR 0010, D3) continua sem tratar miniatura
  ausente: a regeneração cobre isso sob demanda.
- Exibição do aviso de licença do Coil no app: M14, com os demais.
