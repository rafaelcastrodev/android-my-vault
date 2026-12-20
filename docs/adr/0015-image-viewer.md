# ADR 0015 — Visualizador de imagens

**Status:** Aceita (M10, 2026-12-20). O usuário aprovou explicitamente as
quatro opções recomendadas (D1–D4, opção A) antes da implementação,
conforme `CLAUDE.md`, seção "Antes de qualquer alteração", item 4.

## Contexto e escopo

O M9 terminou no commit `e41e7f8`. As células da galeria ainda não são
clicáveis (ADR 0014, D7). O M10 acrescenta abertura de fotos em tela cheia,
zoom por pinça, pan, anterior/próxima por gesto horizontal, orientação,
carga sob demanda e liberação ao sair ou bloquear.

Player de vídeo, mover para pasta e excluir itens continuam nos milestones
M11, M12 e M13. O formato cifrado v1 e o esquema do banco v2 permanecem os
existentes. O ADR 0013, D7, já validou `ImageDecoder` sobre um descritor proxy
alimentado pelo canal decifrado do armazenamento de objetos.

## D1 — Decodificação e fotos grandes

**A — Escolhida:** reaproveitar a fonte proxy do M8 e `ImageDecoder`,
fora da thread principal. Decodificar somente a foto atual para um bitmap
estático ARGB_8888, com orçamento de pixels de
`min(10% da classe de memória, 32 MiB) / 4` e lado máximo de 4096 px,
preservando a proporção e sem ampliar a fonte. Verificar também a alocação
real e tratar falha de memória com erro genérico. O limite se refere ao
bitmap de saída, não a toda a memória do decodificador e da renderização.
Não materializar o arquivo comprimido inteiro num `ByteArray` nem gravar
texto claro em disco. GIF/WebP animados são apresentados como imagem estática.
Formatos aceitos dependem do decodificador do Android no aparelho.

Limitação explícita: o zoom amplia o bitmap decodificado. Em imagens que
excedem o orçamento, não recupera todos os detalhes dos pixels originais.

**B — Alternativa:** decodificação de regiões sob demanda, com cache
limitado de blocos de imagem. Preserva detalhe no zoom de fotos muito
grandes, mas exige uma fonte seekable compatível com o decodificador de
regiões, validação de formatos, transformação EXIF, limites de blocos e
cancelamento. Requer um spike no aparelho antes de fixar a implementação.

Decodificar qualquer foto integralmente sem limite não é recomendado pelo
risco de falta de memória.

## D2 — Propriedade e cache

**A — Escolhida:** manter o Coil e seu cache atual apenas para miniaturas.
A foto aberta tem um carregador e um proprietário próprios, ligados à
entrada do visualizador, sem cache de fotos completas e sem prefetch de
bitmaps vizinhos. Soltar a foto anterior antes de decodificar a próxima;
serializar decodificações. Cancelar pedidos ao sair ou bloquear, fechar
canais e descritores e descartar resultados cuja geração de sessão mudou.
Liberar bitmaps somente depois de deixarem de ser usados pela renderização;
não prometer apagamento determinístico de todas as cópias em RAM.

**B — Alternativa:** estender o Coil com um tipo de pedido para foto completa,
chaves por sessão e cache limitado próprio. Reaproveita o pipeline, mas
introduz retenção de fotos além da tela e exige uma política adicional de
memória e descarte. O cache de miniaturas do ADR 0013 não autoriza essa
extensão automaticamente.

## D3 — Zoom e arbitragem de gestos

**A — Escolhida:** APIs de gestos do Compose já presente no projeto,
com limites explícitos de escala e deslocamento. Pinça amplia/reduz e pan
move a foto ampliada. No encaixe inicial, um gesto horizontal navega entre
fotos; ampliada, o mesmo movimento faz pan. Oferecer também botões acessíveis
de anterior/próxima e restaurar o encaixe ao mudar de foto.

**B — Alternativa:** biblioteca externa de zoom. Reduz código próprio de
gestos, mas exige selecionar versão estável e verificar fonte de imagem,
caches, dependências, manifesto e ciclo de vida antes de incorporá-la.

## D4 — Sequência e navegação

**A — Escolhida:** abrir uma rota em memória com o id da foto e a ordem
da galeria capturada no toque. Consultar somente fotos nos dois sentidos por
keyset `(sortDate, id)`, com consultas limitadas e sem carregar a coleção.
Vídeos são pulados até o M11. As consultas devem filtrar o tipo no banco,
sem percorrer páginas mistas em memória para encontrar a foto vizinha.
Exibir erro genérico para um item ausente, corrompido ou incompatível,
mantendo a possibilidade de fechar/navegar. O bloqueio descarta a rota,
como no ADR 0006. Não salvar ids ou estado privado em Bundle.

**B — Alternativa:** sequência mista com páginas informando que vídeo ainda
não está disponível. Mantém a adjacência visual da grade, mas introduz
páginas sem conteúdo até o M11.

## Alterações implementadas

- Criados `feature/viewer` para rota, tela, estado e gestos; `data/viewer`
  para decodificação, orçamento de memória e acesso aos vizinhos.
- Extraída a fonte proxy reutilizável de `EncryptedThumbnailRenderer`,
  preservando os testes de regressão da regeneração de miniaturas.
- Alterados `VaultRoute`, `VaultNavigator`, `VaultNavHost`, `GalleryRoute` e
  `GalleryScreen` para abrir fotos e ocultar a navegação de topo no visualizador.
- Componentes integrados pelo `AppContainer`; estendidos DAO/repositório com
  consultas limitadas para fotos; acrescentadas strings em português.
- Cobertos orçamento de pixels, vizinhos e ordem, limites dos gestos,
  cancelamento e geração da sessão; testes Android para decodificação real,
  EXIF, formatos, rotação, abertura/fechamento, privacidade e regressões.
- Atualizados README, spec, navegação e resultados deste ADR.

## Riscos e verificações pendentes

O principal compromisso de D1-A é a perda de detalhe no zoom de fotos que
precisam ser reduzidas. A memória transitória dos decodificadores e da GPU
não tem teto global medido neste milestone. A disputa entre pan e navegação
foi validada por testes de gestos. Uma decodificação nativa já em andamento
pode não cancelar imediatamente; seu resultado não deve voltar à UI após
o bloqueio e deve ser liberado ao retornar.

O ambiente Windows foi preparado com Microsoft OpenJDK 21.0.13.1,
plataforma Android 37.2 e Build Tools 36.1.0 (o AGP também instalou
36.0.0). `local.properties` aponta para o SDK do usuário com barras `/` e
o separador de unidade escapado (`C\:/...`).
A assinatura do APK existente diferia da chave de debug gerada neste
Windows. O usuário confirmou que os dados eram descartáveis e depois
autorizou explicitamente desinstalar o app para instalar o novo build.
App e APK de teste foram substituídos; testes no moto g86, usuário 0.
A autorização é específica desta sessão e não muda a regra geral de
preservar Vaults existentes antes de instalação/testes.

## Detalhes de implementação

- `SessionPhotoViewer` não guarda imagens: compartilha somente o mutex.
  `ViewerViewModel` é o dono da foto atual, vinculado à geração capturada
  ao abrir a rota. A imagem anterior sai do estado, a composição confirma
  um frame sem ela e só então inicia o próximo decode.
- Leitura cancelada fecha o canal mesmo quando o decoder nativo ainda não
  retornou. O callback proxy recusa leituras depois do cancelamento ou
  mudança de geração; falhas viram EIO, sem causa privada. O descritor e a
  HandlerThread fecham no `finally`, preservando a espera de até dois
  segundos por `onRelease` do M8 antes de `quitSafely`. Um bitmap não publicado é reciclado
  em falha/cancelamento; um bitmap publicado é solto para GC, sem arriscar
  reciclar pixels ainda usados pelo renderer.
- ARGB_8888 de software e sRGB, sem aceitar imagem parcial após falha de
  leitura, com `allocationByteCount` conferido. O cache Coil permanece
  exclusivo das miniaturas. Nenhuma dependência, permissão ou migração nova.
- SQL das fotos usa os índices existentes e `LIMIT 1`, com filtro `IMAGE`
  no banco. O cursor inicial vem da célula da galeria, então a navegação
  ainda encontra vizinhos quando o item atual está ausente. A ordem é
  capturada no toque e permanece na entrada, sem materializar a coleção.
- Zoom 1×–5×, swipe horizontal de 64 dp com predominância de 1,5×;
  multitoque e gestos iniciados com zoom não navegam. Troca de foto e
  tamanho de viewport restauram o encaixe. Botões e ações acessíveis de
  zoom/restaurar encaixe, textos em `strings.xml`.
- Entrada Navigation 3 com chave fixa `viewer` e `toString` sem dados.
  Foto, vizinhos, ordem e bitmap não vão para estado salvável. Botão fechar
  e voltar do sistema cancelam antes da animação; bloqueio fecha a tela e
  descarta a entrada.

## Validação

Os testes JVM novos cobrem orçamento por memória/pixels/lado e dimensões
extremas, escala/pan/foco/limites de gestos, espera pela retirada da imagem,
ordem capturada, erro/nova tentativa, sessão/bloqueio, cancelamento de
decoder não cooperativo, descarte tardio, fechamento do canal, ausência de
cache e serialização de pedidos concorrentes.

No Android, `BitmapPhotoDecoderTest` usa conteúdo cifrado real: JPEG
5000×3000 limitado pelo orçamento, alocação ARGB_8888 real, oito orientações
EXIF (incluindo espelhamento), PNG/WebP e GIF animado como imagem estática, fonte incompatível e
leitura cancelada. Decodificação fora da main thread, sem arquivos em cache
nem temporários decifrados, e sem threads proxy remanescentes depois das
aberturas repetidas. Isso não mede um teto global de memória nativa/GPU.

`GalleryPagingDatabaseTest` confere as duas consultas de foto como buscas
por faixa nos índices, e vizinhos com 10 000 linhas, vídeos intercalados,
datas empatadas, limites e âncora excluída. `ViewerFlowTest` abre as fotos
cifradas da galeria, navega pulando vídeos, aplica pinça/pan, usa botões,
trata corrupção/nova tentativa/voltar, gira a activity, confere a ausência
dos IDs no Bundle salvo e bloqueia o Vault.

Os testes JVM anteriores foram ajustados apenas para portabilidade:
caminhos de comparação com `/` e erro de leitura reproduzido por diretório
no lugar do objeto, em vez de depender de `File.setReadable(false)`.
O teste de links simbólicos permaneceu inalterado e ativo; a suíte foi
executada com o privilégio Windows necessário, via UAC autorizado pelo
usuário. Não houve exclusão nem supressão de testes.

### Resultados em 2026-12-20

- JVM: 413 testes, zero falhas, incluindo criação real de links simbólicos.
- `spotlessCheck check assembleRelease`: sucesso após corrigir o escape
  da unidade Windows em `local.properties`. Manifestos debug/release com
  zero problemas; sem dependências, permissões ou migrações novas.
- Primeira suíte Android completa: 121 testes, uma falha de timeout no
  primeiro desbloqueio de
  `AppNavigationTest.lockFromSettingsDisposesContentAndReopensAtGallery`,
  três benchmarks opt-in pulados. Os testes do M10 passaram.
- Reexecução sem alterar o teste de navegação: sucesso. Essa execução
  incluiu os sete testes atualizados do M10 (GIF animado e preservação da
  foto atual após navegar/girar): oito testes, zero falhas.
- Reexecução da suíte Android completa: 121 testes, zero falhas, três
  benchmarks opt-in pulados. O timeout inicial não reapareceu.
- Após preservar também a espera por `onRelease` na fonte compartilhada:
  20 regressões Android de miniaturas e visualizador, zero falhas.
  `spotlessCheck`, lint, manifestos e `assembleRelease` passaram novamente.
  A última reexecução JVM, após a confirmação UAC, também passou:
  413 testes, zero falhas, incluindo o teste de links simbólicos.
- Vetores dourados `.bin`: ambos byte a byte iguais ao commit anterior.
  Os testes manuais de digital dispensados no ADR 0009 não foram executados.

## Referências

- [ImageDecoder](https://developer.android.com/reference/android/graphics/ImageDecoder)
- [StorageManager.openProxyFileDescriptor](https://developer.android.com/reference/android/os/storage/StorageManager)
- [Gestos multitoque do Compose](https://developer.android.com/develop/ui/compose/touch-input/pointer-input/multi-touch)
- ADRs 0006, 0013 e 0014.
