# Plano — Exportar para a galeria e backup criptografado

**Criado em:** 2026-12-23, sobre a versão 1.0.0 (`7694fa8`).
**Estado:** Atividade 1 concluída na versão 1.1.0 (2026-12-23); Atividade 2
planejada em sessões em [`plan-backup.md`](plan-backup.md). E1–E7 foram
aprovadas; onde o texto da Atividade 1 divergir do ADR 0021, vale o ADR.

| Atividade | Resultado | Versão | ADR |
|---|---|---|---|
| 1. Exportar para a galeria | Devolver fotos e vídeos escolhidos à galeria do aparelho | 1.1.0 (`versionCode` 3) | 0021 |
| 2. Backup e restauração | Levar o Vault inteiro, cifrado, para outro aparelho ou para depois de um reset | 1.2.0 (`versionCode` 4) | 0022 |

São independentes. A 1 vem antes por ser menor e já dar uma saída para itens
importantes. **Até a Atividade 2 terminar com uma restauração testada, resetar
o aparelho ou desinstalar o app apaga o Vault definitivamente.**

## Regras do plano

- As decisões abaixo (`E*` e `B*`) trazem uma recomendação, não uma aprovação.
  Cada atividade começa pelo ADR, com as opções, e **espera a aprovação do
  usuário antes de qualquer código** (`CLAUDE.md`, "Antes de qualquer
  alteração", item 4).
- Nenhuma permissão nova. `INTERNET` e acesso amplo a armazenamento continuam
  proibidos; a allowlist de `app/build.gradle.kts` não muda.
- Esquema do banco (v3) e formato cifrado dos objetos (v1) não mudam. Se uma
  das atividades precisar mudá-los, parar e apresentar o motivo.
- Progresso, erros e resultados não expõem nome, caminho, URI ou ID em log,
  notificação ou `toString`.

## Fatos da plataforma

Páginas consultadas em 2026-12-23:

- Inserir e alterar mídia do próprio app no MediaStore não exige permissão de
  armazenamento. Depois de reinstalar, o app deixa de ser tratado como dono
  dos arquivos que criou.
  https://developer.android.com/training/data-storage/shared/media
- Com `IS_PENDING = 1`, só o dono abre o arquivo. Itens nunca publicados
  expiram, "tipicamente" em 7 dias. `DATE_TAKEN` é somente leitura e vem do
  EXIF ou dos metadados do vídeo.
  https://developer.android.com/reference/android/provider/MediaStore.MediaColumns
- `ACTION_OPEN_DOCUMENT_TREE` não aceita a raiz do armazenamento interno, a
  raiz de cartões SD considerados confiáveis nem a pasta `Download`; é preciso
  uma subpasta. A permissão persistida se perde se a pasta for movida ou
  apagada.
  https://developer.android.com/training/data-storage/shared/documents-files

Não confirmado na documentação, a verificar no aparelho: a lista exata de
diretórios aceitos por tipo na inserção (as páginas citam `DCIM/`,
`Pictures/` e `Movies/`) e os tipos MIME aceitos.

---

## Atividade 1 — Exportar para a galeria

### Objetivo

A partir da seleção na galeria e nas pastas, do visualizador ou do player, o
usuário exporta uma ou mais mídias para a galeria do aparelho, mantendo ou
removendo o item do Vault.

### Regra que muda

`CLAUDE.md` proíbe gravar conteúdo descriptografado em armazenamento público
ou no MediaStore, e a spec (2.1, 2.5) diz o mesmo. A exceção proposta é
restrita: **só por exportação explícita e confirmada pelo usuário, dos itens
escolhidos, direto para o MediaStore.** Continua proibido qualquer arquivo
temporário descriptografado em outro lugar. Aprovada a exceção, atualizar
`CLAUDE.md` e a spec junto com o ADR 0021.

### Decisões do ADR 0021

| # | Decisão | Recomendação | Alternativas |
|---|---|---|---|
| E1 | Destino | MediaStore, com `IS_PENDING` até a validação | SAF, com pasta escolhida pelo usuário: mais flexível, mas o parcial pode ficar visível |
| E2 | Pasta | `Pictures/Exportados` e `Movies/Exportados` | `DCIM/…`; nome que cite o Vault (revela o app) |
| E3 | Copiar ou mover | Uma ação "Exportar", cujo diálogo oferece "Manter no Vault" (padrão) e "Remover do Vault depois de exportar" | Dois botões na barra |
| E4 | Quando remover do Vault | No fim do lote, só os itens validados e publicados. Se o lote for interrompido, nada é removido | Remover item a item |
| E5 | Bloqueio durante a exportação | Cancela, apaga o item pendente e mantém os já publicados | Continuar com o app bloqueado (mantém as chaves em memória) |
| E6 | Nome do arquivo | `IMG_`/`VID_` + data e hora do item + extensão pelo MIME; o MediaStore resolve colisões | Nome aleatório |
| E7 | Data | Não alterar os bytes. Mídia sem EXIF pode aparecer com a data da exportação; informar no diálogo | Regravar EXIF (muda o arquivo e o SHA-256) |

Motivo do nome em E3: "Mover" já significa mover entre pastas (ADR 0017).

### Fluxo por item

1. Conferir a sessão, o status `READY` e o espaço livre.
2. Inserir a linha no MediaStore com `IS_PENDING = 1`.
3. Copiar `VaultObjectStore.openInputStream` para o descritor em blocos,
   calculando o SHA-256; `fsync`.
4. Reler o arquivo gravado e comparar tamanho e SHA-256 com o que foi lido do
   Vault e com `contentSha256`. Linhas do esquema v1 podem não ter esse hash;
   nelas vale só a primeira comparação.
5. Publicar com `IS_PENDING = 0`.
6. Qualquer falha ou cancelamento antes do passo 5 apaga a linha pendente, em
   `NonCancellable`.

Se o processo morrer, a linha pendente fica para trás. Uma limpeza na partida
do processo, antes de aceitar exportações, apaga as pendências do próprio app
nas pastas de E2. Ela não depende do desbloqueio, e nada é gravado no banco.

### Etapas

1. **ADR 0021.** Ler os ADRs 0010, 0011, 0012, 0017, 0018 e 0019; escrever a
   proposta e **aguardar aprovação**.
2. **Dados.** `MediaExporter` em `data/media`, no escopo da aplicação, atrás
   de uma porta para o MediaStore que permita testar na JVM. Expor o SHA-256
   do item (`MediaItem` não o traz hoje). Limpeza de pendências.
3. **Remoção.** Reutilizar `MediaDeleter`. Ele pede a trava do importador
   (`holdIdle`) e pode devolver `ImportBusy`; nesse caso, informar que a cópia
   foi feita e o item continua no Vault.
4. **UI.** "Exportar" na barra de seleção de "Todas as mídias", pasta e "Sem
   pasta", no visualizador e no player. As barras já têm várias ações: usar um
   menu se faltar espaço. Diálogo com contagem, opção de E3 e o aviso de que
   outros apps verão a mídia e de que apps de nuvem podem enviá-la. Progresso
   com cancelamento e resultado do lote. Manter a tela ligada durante a cópia.
5. **Testes e documentação.** Ver abaixo. Atualizar spec, `README.md`,
   `CLAUDE.md` e o índice de ADRs.
6. **Versão 1.1.0.** O build assinado depende da senha digitada pelo usuário
   (`docs/release.md`).

### Testes

- **JVM:** ordem do fluxo; falha em cada passo apaga a pendência; hash
  divergente não publica; cancelamento e bloqueio; lote parcial; remoção só
  dos validados; `ImportBusy`; nomes e extensões por MIME.
- **Aparelho:** foto e vídeo com bytes idênticos aos importados; item visível
  por consulta ao MediaStore só depois de publicado; bloqueio no meio; limpeza
  na partida; objeto corrompido não publica; HEIC, WebP, GIF, MOV e MKV.
- `PrivacyScanTest` continua exigindo zero itens no MediaStore ao importar e
  visualizar. A exportação ganha um teste próprio, sem afrouxar esse.
- Os testes apagam do MediaStore tudo o que criarem.
- **Manual, pelo usuário:** exportar uma foto e um vídeo e conferir no app de
  galeria; exportar com remoção; bloquear a tela durante um vídeo longo.

### Critérios de aceite

- Nenhum item sai do Vault sem uma cópia publicada e validada por hash.
- Nenhum arquivo parcial fica visível a outros apps. **Nota:** não vale para
  apps com acesso a todos os arquivos, que leem o parcial pelo caminho. É um
  limite do MediaStore, verificado no aparelho e aceito no ADR 0021.
- Fora do MediaStore, nenhum byte descriptografado é gravado.
- Manifesto sem permissão nova.
- `./gradlew spotlessCheck check assembleRelease` e
  `./gradlew connectedDebugAndroidTest` verdes.

### Fora do escopo

Botão "Compartilhar", exportar uma pasta inteira ou tudo de uma vez, escolher
a pasta de destino, conversão de formato.

---

## Atividade 2 — Backup criptografado e restauração

Objetivo, decisões, sessões de execução, critérios de aceite e a lista "Antes
de resetar o aparelho" estão em [`plan-backup.md`](plan-backup.md).
