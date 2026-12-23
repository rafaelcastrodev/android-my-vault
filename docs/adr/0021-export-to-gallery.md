# ADR 0021 — Exportar para a galeria

**Status:** Aceita (2026-12-23). O usuário aprovou a exceção à regra de
armazenamento e E1–E7, todas na opção A, em 2026-12-23, antes de qualquer
código, conforme `CLAUDE.md`, seção "Antes de qualquer alteração", item 4. As
"Escolhas de implementação" derivam dessas decisões e não mudam nenhuma.

## Contexto e escopo

Hoje uma mídia só sai do Vault por exclusão. A Atividade 1 de
`docs/plan-export-and-backup.md` acrescenta a exportação: a partir da
seleção na galeria e nas pastas, do visualizador ou do player, o usuário
devolve uma ou mais mídias à galeria do aparelho e escolhe se o item
continua no Vault.

Fora do escopo: "Compartilhar", exportar uma pasta inteira ou tudo, escolher
a pasta de destino, converter formato. Esquema do banco (v3), formato
cifrado (v1) e permissões do manifesto não mudam.

## Exceção à regra de armazenamento

A regra anterior a este ADR proibia conteúdo descriptografado no MediaStore:

- `CLAUDE.md`, "Regras invioláveis": "Nunca gravar conteúdo descriptografado
  em armazenamento público, MediaStore, cache compartilhado ou externo;
  nenhum arquivo temporário descriptografado permanente."
- Spec 2.1: não armazenar originais descriptografados em diretórios públicos
  ou no MediaStore.
- Spec 2.5: já prevê "uma futura funcionalidade de exportação explícita",
  mas só ao tratar de `FileProvider` e URIs compartilháveis.

**Opções**

- **A — Exceção restrita (escolhida).** Texto em `CLAUDE.md`, logo depois da
  regra:

  > Única exceção (ADR 0021): a exportação pedida e confirmada pelo usuário
  > grava os itens escolhidos direto no MediaStore. Nenhum outro destino,
  > cópia intermediária ou temporário descriptografado é permitido.

  A spec recebe a mesma ressalva em 2.1 e 2.5 e um requisito novo, RF-12.
- **B — Manter a proibição.** A Atividade 1 não é feita; tirar uma mídia do
  Vault continua impossível.

**O que a exceção implica.** Depois de publicada, a cópia está fora da
proteção do Vault: outros apps com acesso a fotos a leem, apps de nuvem podem
enviá-la, e apagá-la da galeria não alcança essas cópias. O diálogo de
confirmação informa isso.

## E1 — Destino

- **A — MediaStore com `IS_PENDING = 1` até a validação (escolhida).** Sem
  permissão nova. A documentação diz que só o dono abre um item pendente, e
  que pendências não publicadas expiram, tipicamente em 7 dias.
- **B — SAF, com pasta escolhida pelo usuário.** Mais flexível, inclusive
  para cartão SD, mas sem estado pendente: um arquivo parcial pode ficar
  visível.

Motivo: só A fecha o parcial aos apps que têm apenas acesso a mídia. A
verificação no aparelho mostrou um limite: apps com acesso a todos os arquivos
leem o parcial (ver "Verificação no aparelho").

## E2 — Pasta

- **A — `Pictures/Exportados` e `Movies/Exportados` (escolhida).** Diretórios
  documentados para imagens e vídeos; o nome não cita o Vault.
- **B — `DCIM/…`.** Mistura com a câmera, e alguns apps de nuvem enviam essa
  pasta por padrão (não verificado).
- **C — Pasta com o nome do app.** Mais fácil de achar, mas revela o Vault.

**Limite de A:** o MediaStore registra o pacote que criou o item
(`OWNER_PACKAGE_NAME`). Desde o Android 14, a leitura desse campo depende da
visibilidade de pacotes. A pasta não denuncia o app, mas o registro existe.

## E3 — Copiar ou mover

- **A — Uma ação "Exportar" (escolhida).** O diálogo oferece "Manter no
  Vault" (padrão) e "Remover do Vault depois de exportar".
- **B — Duas ações na barra.** Um toque a menos, mais itens numa barra já
  cheia e maior risco de remover por engano.

"Mover" não é usado: já significa mover entre pastas (ADR 0017).

## E4 — Quando remover do Vault

- **A — No fim do lote (escolhida).** Só saem os itens validados e
  publicados. Item que falhou fica no Vault e não impede a remoção dos
  outros. Lote interrompido, por cancelamento ou bloqueio, não remove nada.
- **B — Item a item.** Libera espaço durante o lote, mas uma interrupção
  deixa parte da seleção fora do Vault e parte dentro.

**Acréscimo ao plano, incluído em A.** Entre publicar o primeiro item e
terminar o lote podem passar minutos, e nesse intervalo a cópia pode ser
apagada por outro app. Logo antes da remoção, cada cópia é conferida de novo:
continua publicada, abre e tem o tamanho esperado. Ela também é sincronizada
(`fsync`) depois da publicação, que pode renomear o arquivo. A que não passar
mantém o item no Vault.

A remoção usa o `MediaDeleter` (ADR 0018). Se ele responder `ImportBusy`
(importação em andamento ou resultado ainda aberto) ou `Failed`, a mensagem
diz que a cópia foi feita e os itens continuam no Vault.

## E5 — Bloqueio durante a exportação

- **A — Cancela (escolhida).** O item pendente é apagado, os já publicados
  ficam e nada é removido do Vault. É o comportamento da importação
  (ADR 0011, D2). A tela fica ligada durante a cópia.
- **B — Continua bloqueado.** Um vídeo longo termina em segundo plano, mas as
  chaves ficam em memória com o Vault bloqueado, contra o ADR 0009.

**Limites de A:**

- Com o bloqueio "Imediatamente", sair do app cancela a exportação. Com
  tolerância, ela segue até o prazo (ADR 0019, D1).
- O cancelamento é cooperativo: a referência à chave de conteúdo só é solta
  quando o bloco em curso termina.
- Uma remoção já iniciada vai até o fim, como no ADR 0018.

## E6 — Nome do arquivo

- **A — `IMG_`/`VID_` + data e hora + extensão pelo MIME (escolhida).** O
  MediaStore resolve colisões. A data é a original; **sem data original, é a
  da exportação.**
- **B — Igual, mas com a data do item, como está no plano.** Sem data
  original, essa data é a da importação: o nome revelaria quando a mídia
  entrou no Vault e pareceria a data da foto.
- **C — Nome aleatório.** Não revela data, mas dificulta achar o arquivo.

O nome original não é opção: o Vault nunca o guarda (ADR 0007).

A extensão vem de uma tabela para os tipos que o `MimeSniffer` reconhece e,
nos demais, do `MimeTypeMap`. Tipo sem extensão conhecida ou recusado pelo
MediaStore falha com mensagem própria e continua no Vault.

## E7 — Data e metadados

- **A — Não alterar os bytes (escolhida).** O SHA-256 exportado é igual ao
  importado. `DATE_TAKEN` é somente leitura e vem do EXIF ou dos metadados do
  vídeo; mídia sem eles pode aparecer na galeria com a data da exportação. O
  diálogo informa.
- **B — Regravar o EXIF.** Corrige a data em alguns formatos, mas muda o
  arquivo e impede a validação pelo hash guardado.
- **C — Ajustar só a data de modificação do arquivo.** Não muda os bytes, mas
  depende de comportamento não documentado e não foi testado. Pode ser
  avaliado depois, sem desfazer A.

**A cópia exportada é igual à importada, não necessariamente ao arquivo que
estava na galeria.** O Photo Picker remove os metadados de localização por
padrão, e o importador não pede para mantê-los. Uma foto importada assim já
está no Vault sem GPS, e a exportação não o recupera.

## Fluxo por item

1. Conferir sessão, status `READY` e espaço livre.
2. Inserir a linha com `IS_PENDING = 1`.
3. Copiar de `VaultObjectStore.openInputStream` em blocos, calculando o
   SHA-256; `fsync`.
4. Reler o arquivo gravado e comparar tamanho e SHA-256 com o que foi lido do
   Vault e com `contentSha256`. Linhas vindas do esquema v1 podem não ter esse
   hash; nelas vale só a primeira comparação.
5. Publicar com `IS_PENDING = 0`.
6. Falha ou cancelamento antes do passo 5 apaga a linha, em `NonCancellable`.

**Limpeza.** Se o processo morrer, a pendência fica. Na partida do processo,
antes de aceitar exportações, o app apaga as próprias pendências nas pastas
de E2. Não depende do desbloqueio e não grava nada no banco.

## Riscos

| Risco | Tratamento |
|---|---|
| Item removido do Vault sem cópia válida | Validação por hash antes de publicar e nova conferência antes de remover (E4) |
| Parcial visível durante a cópia | `IS_PENDING` fecha o conteúdo a apps com acesso só a mídia, que ainda podem ver o nome da linha. **Limite aceito:** apps com "acesso a todos os arquivos" leem o parcial pelo caminho. `adb` e root ficam fora da garantia |
| Releitura servida pelo cache de memória | Mesmo limite do ADR 0010, D1: não detecta defeito físico posterior. Pesa mais aqui, porque a remoção apaga a outra cópia |
| Limpeza apagar uma exportação em curso | Ela termina antes de a primeira exportação ser aceita |
| Pendência órfã depois de desinstalar o app | O app reinstalado não é mais dono dela; resta a expiração do sistema |
| Nome, URI ou ID em log | Nada é registrado; `toString` só com contagens. O log do próprio sistema não é controlado pelo app |
| Exportar o mesmo item duas vezes | Cria uma segunda cópia; nada é sobrescrito |

## Verificação no aparelho

moto g86 5G (ZF525JVG7R), Android 17, 2026-12-23, com um app-sonda temporário
(removido) e conteúdo fictício de 5 bytes por item, salvo indicação. É comportamento observado,
não documentado; outro aparelho ou versão pode diferir.

| Pergunta | Resultado |
|---|---|
| Tipos aceitos na inserção e na publicação | `image/`: `jpeg`, `png`, `gif`, `webp`, `avif`, `heic`, `heif`, `heic-sequence` (`.heics`), `x-adobe-dng`. `video/`: `mp4`, `quicktime`, `3gpp`, `3gpp2`, `webm`, `x-matroska`, `mp2t` (vira `video/mp2ts` ao publicar) |
| Tipo desconhecido (`image/x-foo`, `video/x-foo`) ou da outra coleção | `IllegalArgumentException` na inserção |
| MIME depois da publicação | O scanner do MediaStore pode reclassificar o contêiner: um MP4 com marca QuickTime, inserido como `video/quicktime` e nome `.mov`, aparece como `video/mp4`. Nome, coleção e bytes não mudam (`MediaExportIntegrationTest`) |
| Extensão que não combina com o MIME | O MediaStore acrescenta a correta |
| Nomes repetidos em sequência | `" (1)"` a `" (31)"`; o 33º item falha com `IllegalStateException`, cuja mensagem contém o caminho |
| Duas inserções pendentes com o mesmo nome no mesmo segundo | Devolvem **a mesma linha** |
| Parcial em disco | `.pending-<expiração>-<nome>`, com expiração de 7 dias |
| App com `READ_MEDIA_IMAGES` | Vê a linha pendente (e o nome) se pedir pendentes; não abre o conteúdo |
| App com acesso a todos os arquivos | **Lê o parcial** pelo caminho do arquivo |
| Limpeza por `MATCH_ONLY` + `OWNER_PACKAGE_NAME` + `RELATIVE_PATH` | Apaga as pendências do próprio app |

Consequências:

- **O critério "nenhum arquivo parcial fica visível a outros apps" do plano não
  vale para apps com acesso a todos os arquivos.** É limite do MediaStore. O
  mesmo app leria a cópia depois de publicada; a diferença é que também pode
  ler a de uma exportação cancelada, enquanto ela existe.
- Só pode haver uma pendência por vez: os itens são exportados em sequência.
- Depois de 32 itens com o mesmo nome, a exportação abre séries `_2`, `_3`…
- Exceções do MediaStore nunca são propagadas nem encadeadas: a mensagem traz
  caminho.

## Escolhas de implementação

- **Porta `SharedGallery`** (`data/media`): espaço, inserir, gravar, reler,
  publicar, conferir, apagar e limpar. `MediaStoreSharedGallery` é a única
  classe que grava conteúdo decifrado fora do Vault. Erros tipados, com
  mensagem fixa e sem causa.
- **`MediaExporter`** no escopo da aplicação, uma exportação por vez, presa à
  geração da sessão capturada quando a confirmação abre. Um bloqueio entre a
  confirmação e o início não exporta nada.
- **Sem ponto de suspensão entre inserir e publicar:** a linha pendente é
  sempre apagada na saída, sem depender de `NonCancellable`.
- **Cancelável até a remoção começar.** A partir dela, nem o usuário nem o
  bloqueio a interrompem (ADR 0018, D4).
- **`ContentHash`** expõe `contentSha256` no domínio, comparado por valor e
  ausente do `toString`.
- **Resultado:** contagens por motivo. Os IDs exportados e removidos servem só
  para a tela tirar itens da seleção e trocar de foto; um bloqueio os apaga,
  inclusive de um resultado já exibido. As contagens continuam e aparecem
  depois do desbloqueio.
- **UI (`feature/export`):** a confirmação pertence ao ViewModel de cada tela
  e é descartada no bloqueio. Progresso e resultado têm um só ponto de
  exibição, na raiz da área desbloqueada, porque o estado é da aplicação e
  sobrevive ao visualizador e ao player que fecham.
- **Menu com `SecureOn`:** a barra de seleção mantém "Mover" e "Excluir" e
  ganha um menu com "Exportar". No visualizador e no player, "Mover",
  "Exportar" e "Excluir" foram para o menu. No player, o menu aberto conta
  como toque, para os controles não sumirem, e "Exportar" pausa.
- **Tela ligada** por `keepScreenOn` na view do diálogo de progresso, separada
  da usada pela importação e pelo player.

## Testes

- **JVM:** ordem do fluxo; falha em cada passo apaga a pendência; hash
  divergente não publica; cancelamento e bloqueio; lote parcial; cópia que
  sumiu antes da remoção mantém o item; `ImportBusy`; nomes e extensões.
- **Aparelho:** bytes idênticos aos importados, inclusive JPEG com GPS no
  EXIF; item visível só depois de publicado; bloqueio no meio; limpeza na partida; objeto corrompido; HEIC,
  WebP, GIF, MOV e MKV, o que confirma pastas e tipos aceitos.
- `PrivacyScanTest` continua exigindo zero itens no MediaStore e passa a
  pedir também os pendentes, que a consulta atual não inclui explicitamente.
- Os testes apagam do MediaStore tudo o que criarem.

O HEIC e o MKV do teste têm só o cabeçalho do formato e bytes aleatórios, e o
MOV é um MP4 com a marca trocada. Eles provam o tipo, a extensão e os bytes,
não a exibição na galeria.

### Resultados em 2026-12-23

`./gradlew spotlessCheck check assembleRelease`: sucesso; 633 testes JVM, 0
falhas. Manifesto mesclado de release sem permissão nova.

`./gradlew connectedDebugAndroidTest`: 207 testes, 193 passaram, 14 ignorados
(opt-in), 0 falhas. Nenhum item de teste ficou no MediaStore.

Roteiro manual da exportação no aparelho: aprovado pelo usuário em
2026-12-23.

## Fontes consultadas em 2026-12-23

- https://developer.android.com/reference/android/provider/MediaStore.MediaColumns
  — `IS_PENDING`, `DATE_EXPIRES`, `DATE_TAKEN`, `OWNER_PACKAGE_NAME`,
  `RELATIVE_PATH`.
- https://developer.android.com/training/data-storage/shared/media — mídia do
  próprio app sem permissão, pastas por tipo, perda da propriedade ao
  reinstalar.
- https://developer.android.com/reference/android/provider/MediaStore —
  localização removida por padrão no Photo Picker
  (`EXTRA_REQUEST_LOCATION_METADATA_ACCESS`).

Não encontrado nessas páginas: como o MediaStore resolve nomes repetidos e a
lista de tipos MIME aceitos. Os dois foram verificados no aparelho (seção
acima).

## Referências

ADR 0007 (dados), 0009 e 0019 (bloqueio), 0010 (objetos), 0011 (importação),
0012 (MediaStore), 0017 (pastas e seleção), 0018 (exclusão). Spec 2.1, 2.2,
2.5 e seção 4.
