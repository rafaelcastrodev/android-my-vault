# ADR 0012 — Exclusão autorizada do original

**Status:** Aceita (M7, 2026-12-17). D1–D7 e os novos códigos de erro foram
aprovados antes da implementação, todos na opção recomendada. As "Escolhas
de implementação" derivam deles e não mudam nenhuma decisão aprovada.

## Contexto

O M6 (ADR 0011) importa uma mídia e termina em `ORIGINAL_REMAINS` sem tocar
no original. O M7 pede a exclusão do original depois da validação da cópia
(spec 2.2, RF-03, seção 8), pelas APIs oficiais e com consentimento do
usuário, sem permissão de mídia nova.

Fatos verificados no código do MediaProvider (AOSP) antes das decisões:

- `MediaStore.createDeleteRequest` só aceita URIs `IMAGES_MEDIA_ID`,
  `VIDEO_MEDIA_ID` e `AUDIO_MEDIA_ID`; uma URI do Photo Picker é recusada
  ("All requested items must be referenced by specific ID").
- No provedor local do picker (`com.android.providers.media.photopicker`) o
  id da URI é o `_ID` do MediaStore (não documentado).
- Sem permissão de mídia, o `PermissionActivity` sempre mostra o diálogo com
  prévia.
- `RESULT_OK` não prova a exclusão: o delete roda com exceção engolida.
- `MediaStore.getMediaUri` converte documentos SAF em URIs do MediaStore.

### Verificação no aparelho (antes de implementar)

moto g86 5G (ZF525JVG7R), Android 17, 2026-12-17, com um teste-sonda
temporário (removido) que gravou uma imagem própria em `Pictures/`, abriu o
Photo Picker e o diálogo de exclusão, e reportou só a forma das URIs (dígitos
trocados por `<n>`, nada em log):

| Pergunta | Resultado |
|---|---|
| Formato da URI do picker | `content://media/picker/<n>/com.android.providers.media.photopicker/media/<n>`; usuário 0; o último segmento é igual ao `_ID` da imagem gravada |
| Diálogo do sistema (`com.google.android.providers.media.module/…PermissionActivity`) | a activity chamadora recebe `ON_PAUSE` e `ON_RESUME`, sem `ON_STOP`: fica **PAUSED** |
| "Negar" | `RESULT_CANCELED`; a URI do picker e a do MediaStore continuam abrindo |
| "Permitir" | `RESULT_OK`; abrir a URI do picker e a do MediaStore lança `FileNotFoundException` |

Nada contradiz as decisões. Como o diálogo só pausa a activity, o bloqueio em
`onStop` (ADR 0009, D2) não dispara durante a confirmação e nenhuma exceção
ao bloqueio foi necessária.

## D1-A — Classificação da origem

`SourceOriginClassifier` (Kotlin puro) e `MediaStoreOriginalDeletion`:

| Origem | Alvo do `createDeleteRequest` |
|---|---|
| `content://media/<volume>/images\|video/media/<id>` | ela mesma, se a coleção bate com o tipo detectado |
| `content://media/picker/<usuário>/com.android.providers.media.photopicker/media/<id>` do próprio usuário | `Images.Media` ou `Video.Media` `getContentUri("external")/<id>`, pelo tipo detectado (D7 do ADR 0011) |
| documento de `com.android.providers.media.documents` ou `com.android.externalstorage.documents` | `MediaStore.getMediaUri`; o resultado precisa ser uma linha de imagem/vídeo do MediaStore |
| qualquer outra (picker de nuvem, outro usuário, `picker_get_content`, `file:`, outros provedores, URI com query, fragmento, user info ou porta) | não excluível (`DELETE_UNSUPPORTED`) |

Nenhuma permissão nova; o manifesto mesclado continua só com `USE_BIOMETRIC`
e a permissão de assinatura do androidx.core.

## D2 — Oferta no diálogo de resultado

Quando a exclusão é possível, o diálogo de resultado troca "OK" por
"Excluir original" e "Manter original". "Excluir original" abre o diálogo do
sistema; "Manter original" fecha o resultado (`ORIGINAL_KEPT`). Enquanto o
diálogo do sistema está aberto, o resultado mostra "Aguardando a confirmação
do Android…" sem botões; depois, a conclusão e "OK".

## D3 — Exclusão permanente

`MediaStore.createDeleteRequest`, não `createTrashRequest`.

## D4 — Conferência antes e depois

- **Antes de oferecer**, e de novo no toque em "Excluir original", a origem
  é aberta (sem ler). Se não abrir, a exclusão não é oferecida
  (`SOURCE_GONE`).
- A operação passa para `ORIGINAL_DELETE_REQUESTED` **antes** de abrir o
  diálogo.
- **Depois de qualquer resultado** (inclusive falha ao criar ou abrir o
  pedido), a origem é aberta de novo:

| Abrir a origem | Status | `errorCode` |
|---|---|---|
| `FileNotFoundException` | `COMPLETED` | — |
| abre, resposta "negar" | `ORIGINAL_REMAINS` | `DELETE_DECLINED` |
| abre, `RESULT_OK` ou diálogo não exibido | `ORIGINAL_REMAINS` | `DELETE_FAILED` |
| outra exceção (`SecurityException`, erro do provedor) | `ORIGINAL_REMAINS` | `DELETE_UNVERIFIED` |

## D5 — Geração da sessão

- A oferta vale só na geração da sessão em que foi feita. O bloqueio a
  descarta: a linha fica em `READY_TO_DELETE_ORIGINAL` e o reconciliador do
  próximo desbloqueio a fecha em `ORIGINAL_REMAINS`.
- `ORIGINAL_DELETE_REQUESTED` encontrado pelo reconciliador recebe a
  conferência do D4 com a `sourceUri`: gone → `COMPLETED`; abre →
  `DELETE_FAILED`; outra falha ou sem URI → `DELETE_UNVERIFIED`.
- Um resultado do diálogo que chega depois de um bloqueio é descartado.

## D6 — Duplicata

"Já estava no Vault" só recebe a oferta depois de o objeto existente ser
relido e decifrado inteiro (`VaultObjectStore.verify`), com tamanho e
SHA-256 iguais aos da origem recém-lida e o item em `READY`. Se a conferência
falhar, não há oferta (`VALIDATION_FAILED`).

## D7 — Mensagens

Nenhuma mensagem alega exclusão de nuvem, lixeiras, backups ou mensageiros
nem promete apagamento físico. Exclusão confirmada: "O original foi excluído
do armazenamento compartilhado do aparelho. O Vault não altera cópias em
nuvem, em lixeiras de outros apps, em backups ou em mensageiros."

## Códigos de erro

Sem migração (a coluna aceita `[A-Z][A-Z0-9_]{0,47}`), gravados com o status
terminal: `ORIGINAL_KEPT`, `DELETE_UNSUPPORTED`, `DELETE_DECLINED`,
`DELETE_FAILED`, `DELETE_UNVERIFIED`, `SOURCE_GONE`.

## Fluxo

```
VERIFYING → transação (item + READY_TO_DELETE_ORIGINAL)
  ├ origem não excluível (D1)            → ORIGINAL_REMAINS / DELETE_UNSUPPORTED
  ├ duplicata sem conferência (D6)       → ORIGINAL_REMAINS / VALIDATION_FAILED
  ├ origem não abre (D4)                 → ORIGINAL_REMAINS / SOURCE_GONE
  └ oferta (geração g)                   resultado com "Excluir" / "Manter"
       ├ Manter                          → ORIGINAL_REMAINS / ORIGINAL_KEPT
       ├ bloqueio                        → (desbloqueio) ORIGINAL_REMAINS
       └ Excluir: origem abre? → ORIGINAL_DELETE_REQUESTED → createDeleteRequest → diálogo do sistema
            ├ resposta na geração g      → conferência D4 → COMPLETED | ORIGINAL_REMAINS
            └ bloqueio antes da resposta → resposta descartada; (desbloqueio) conferência D4
```

## Escolhas de implementação

- **Onde o pedido é criado:** `MediaImporter.requestOriginalDeletion()`
  (escopo de aplicação, `Dispatchers.IO`, sob o mesmo `Mutex` da
  reconciliação) devolve o `IntentSender`; a UI o lança com
  `StartIntentSenderForResult`. O importador é genérico no tipo do pedido
  (`MediaImporter<H, R>`), para os testes JVM usarem `String`.
- **Falha ao lançar:** o `ActivityResultRegistry` devolve `RESULT_CANCELED`
  com `EXTRA_SEND_INTENT_EXCEPTION`; a UI trata como "não exibido"
  (`DELETE_FAILED` se a origem continua abrindo), assim como
  `ActivityNotFoundException`.
- **Reconciliador sem resposta observada:** `ORIGINAL_DELETE_REQUESTED` cuja
  origem ainda abre vira `DELETE_FAILED` (o pedido não excluiu; a resposta do
  diálogo nunca foi vista). `DELETE_DECLINED` só é usado quando a recusa foi
  observada.
- **`SOURCE_GONE` cobre qualquer falha da conferência prévia** (inclusive
  `SecurityException`): em nenhum caso há o que oferecer.
- **Duplicata sem conferência:** reutiliza `VALIDATION_FAILED` (código do M6
  para cópia que não passou na verificação). A cópia existente não é
  reparada aqui; o original fica.
- **Conclusão sem oferta por erro interno** (o registro confirmou e a chamada
  falhou depois, ADR 0011): `ORIGINAL_REMAINS` sem código, mensagem "O
  original continua no aparelho".
- **Bloqueio com a oferta aberta:** o resultado continua visível depois do
  desbloqueio, com "O Vault foi bloqueado antes da exclusão. O original
  continua no aparelho." Com o diálogo do sistema aberto: "…durante a
  exclusão do original. Confira na galeria do aparelho se ele foi excluído."
  Um observador da geração, ativo só enquanto há oferta, faz a troca.
- **Uma decisão por vez:** com uma oferta aberta, `start` responde `BUSY` e
  `dismissResult` é ignorado; a oferta só termina por "Excluir", "Manter" ou
  bloqueio.
- **A prévia** do resultado é recarregada só quando muda a miniatura, não a
  cada mudança de estado do original.
- **Id do usuário:** `Process.myUid() / 100000` (`UserHandle.PER_USER_RANGE`),
  comparado com o segmento de usuário da URI do picker.
- **Conferência sem leitura:** `ContentMediaSource.probe` abre e fecha a URI
  (`openInputStream`), sem ler bytes; `FileNotFoundException` → ausente,
  qualquer outra exceção → indeterminado.
- **Nada em log:** nenhum caminho registra URI, id ou nome; o teste
  instrumentado confere o logcat do processo.

## API

| Tipo | Papel |
|---|---|
| `SourceOriginClassifier`, `SourceOrigin` (`data/media`) | D1-A, Kotlin puro |
| `OriginalDeletion<R>`, `MediaStoreOriginalDeletion` | alvo do pedido (D1-A, `getMediaUri`) e `createDeleteRequest` (D3) |
| `SourcePresence`, `MediaSource.probe` | conferência do D4 |
| `MediaImporter` / `MediaImportGateway<R>` | `requestOriginalDeletion`, `onDeletionAnswer`, `keepOriginal`; oferta por geração (D5); D6 |
| `OriginalState`, `OriginalOutcome`, `DeletionAnswer` | estado do original no resultado |
| `ImportReconciler(operations, probe)` | D5 para `ORIGINAL_DELETE_REQUESTED` |
| `ImportViewModel<R>`, `ImportDialogs`, `GalleryRoute` | botões, lançamento do diálogo do sistema, mensagens (D2, D7) |

## Testes

- JVM: classificador (picker local do próprio usuário e de outro, nuvem,
  `picker_get_content`, MediaStore por volume/coleção/tipo, ids inválidos,
  query/fragmento/user info/porta, `file:`/`https:`, documentos SAF e outros
  provedores); importador com fakes e store real (oferta e "Manter", exclusão
  confirmada → `COMPLETED`, recusa, `RESULT_OK` sem exclusão, conferência
  indeterminada, pedido que não pode ser criado, diálogo não exibido, origem
  ausente antes da oferta e no toque, duplicata conferida e com cópia
  existente corrompida ou ausente, bloqueio com oferta, bloqueio com o
  diálogo aberto e resposta descartada, reconciliação que pula a oferta da
  sessão, bloqueio durante a preparação da oferta); reconciliador (gone,
  abre, indeterminado, sem URI, operação ativa); `ImportViewModel` (pedido
  entregue uma vez, respostas, prévia não recarregada).
- Instrumentados (ZF525JVG7R), app real com `MainActivity`:
  `OriginalDeletionFlowTest` grava uma imagem própria em
  `Pictures/MyVaultTest/` pelo MediaStore e importa pela URI do MediaStore
  (o picker exige uma pessoa). Toca "Excluir original", responde ao diálogo
  real do sistema por UiAutomation e confere: Vault desbloqueado e activity
  não parada com o diálogo aberto; "Negar" → `DELETE_DECLINED` e origem
  abrindo; reimportação → duplicata com oferta (D6); "Permitir" →
  `COMPLETED`, origem com `FileNotFoundException` e linha do MediaStore
  ausente; cópia do Vault íntegra; nenhuma URI ou id no logcat do processo.
  Segundo caso: "Manter original" → `ORIGINAL_KEPT` sem diálogo do sistema.
  As imagens remanescentes são apagadas no `@After`.
- Os testes do M6 com URIs `file:` passam a esperar `DELETE_UNSUPPORTED`.

### Resultados

moto g86 5G, Android 17, 2026-12-17: `spotlessCheck check assembleRelease`
sem erros; testes JVM 347, 0 falhas; `connectedDebugAndroidTest` 90 testes,
0 falhas (3 medições opt-in puladas).

### Teste manual (Photo Picker real)

Executado pelo usuário no aparelho de referência (2026-12-18): três imagens
de teste em `Pictures/MyVaultManualTest/`, importadas pelo Photo Picker.
"Excluir original" → "Permitir": original excluído e resultado de sucesso;
"Excluir original" → "Negar": original mantido e informado; "Manter
original": original mantido. Os três comportamentos conferem com o esperado.

## Limites

- A correspondência id do picker = `_ID` do MediaStore não é documentada; foi
  verificada no aparelho de referência. Se mudar, o diálogo do sistema mostra
  a prévia do item que seria excluído, e a conferência do D4 só marca
  `COMPLETED` se a origem selecionada deixar de abrir.
- A concessão da URI do picker não sobrevive ao processo: um
  `ORIGINAL_DELETE_REQUESTED` reconciliado depois de o processo morrer
  costuma ficar `DELETE_UNVERIFIED`.
- Excluir pelo MediaStore remove o arquivo da área compartilhada; não há
  garantia de sobrescrita física (spec 2.2, risco 7), e cópias em nuvem,
  lixeiras de outros apps, backups e mensageiros não são afetadas.
- Uma cópia existente que falha na conferência do D6 não é reparada no M7.

## Consequências

- Nenhuma migração: o esquema continua na versão 2.
- A máquina de estados do ADR 0007 passa a usar `ORIGINAL_DELETE_REQUESTED`
  e `COMPLETED`; nenhuma transição nova.
- Nenhuma exceção ao bloqueio em `onStop` (ADR 0009, D2): o diálogo do
  sistema só pausa a activity.
- Como no M6, cada importação trata uma mídia; o resumo de lote da spec 9.6
  não existe ainda. **M15 (ADR 0020, D2):** no lote, um único
  `createDeleteRequest` reúne os originais excluíveis, com conferência
  individual depois e motivo por item no resumo.
