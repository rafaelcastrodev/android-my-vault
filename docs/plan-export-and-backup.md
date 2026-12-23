# Plano — Exportar para a galeria e backup criptografado

**Criado em:** 2026-12-23, sobre a versão 1.0.0 (`7694fa8`).
**Estado:** Atividade 1 concluída na versão 1.1.0 (2026-12-23); Atividade 2 não
iniciada. E1–E7 foram aprovadas; onde o texto da Atividade 1 divergir do
ADR 0021, vale o ADR.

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

### Objetivo

Gravar o Vault inteiro, cifrado, numa pasta escolhida pelo usuário (pendrive,
cartão SD ou pasta depois copiada para um PC) e restaurá-lo num app recém
instalado, no mesmo aparelho ou em outro com Android 13+ e arm64.

### Por que é viável sem recriptografar

As mídias são cifradas pelo keyset Tink, que não depende do aparelho. Só o
slot de PIN (`K_pin`) e o slot biométrico (`K_bio`) dependem do Keystore. O
payload protegido por eles (`KeyPayload`: chave do banco e keyset) pode ganhar
um terceiro slot, aberto por um código de recuperação. Os objetos vão para o
backup como estão, com o mesmo nome físico, porque a autenticação de cada
objeto é vinculada ao nome (ADR 0008, D5).

### Regra que muda

A spec define "sem backup" (cabeçalho, 1.1 e 1.2) e "não criar uma porta dos
fundos de recuperação" (2.4). O backup proposto é manual, local e cifrado;
nuvem e backup automático do Android continuam proibidos. O código de
recuperação é um segundo segredo com acesso total ao conteúdo do backup, e
isso precisa ser aceito explicitamente no ADR 0022.

### Decisões do ADR 0022

| # | Decisão | Recomendação | Alternativas |
|---|---|---|---|
| B1 | Formato | Pasta com os objetos cifrados; os próximos backups copiam só os novos | Arquivo único: mais fácil de mover, mas refaz tudo a cada vez e o FAT32 limita arquivos a 4 GB |
| B2 | Segredo | Código aleatório de 128 bits gerado pelo app, com dígitos de verificação | Senha do usuário: exige KDF forte (Argon2id, dependência nova) e depende da qualidade da senha. O PIN não serve: 10^6 combinações testáveis fora do aparelho |
| B3 | Slot de backup | Chave derivada do código por HKDF-SHA256 e payload selado com AES-256-GCM, com cabeçalho versionado como AAD; primitivas do JCA/Tink | PBKDF2 já existente: custo sem ganho com 128 bits de entropia |
| B4 | Código nos próximos backups | Guardar no banco cifrado o slot já selado e reutilizá-lo. O app não guarda o código. "Gerar novo código" cria outro slot | Pedir o código a cada backup |
| B5 | Cópia do banco | Definir no spike: cópia do arquivo sob trava de escrita ou `VACUUM INTO` do SQLCipher | Exportar os metadados em formato próprio |
| B6 | Miniaturas | Não copiar; são regeneradas sob demanda (ADR 0013, D6) | Copiar: restauração mais rápida de navegar, com o dobro de arquivos |
| B7 | Itens excluídos do Vault | Removidos do backup depois de o novo backup ser confirmado | Manter para sempre no backup |
| B8 | Restauração | Só com o app sem Vault, na tela de primeiro acesso | Mesclar com um Vault existente |

Riscos a registrar no ADR:

- Quem tiver a pasta e o código abre todo o conteúdo.
- Gerar um código novo não invalida cópias antigas da pasta.
- Sem o código, o backup não pode ser aberto.
- A pasta revela a quantidade, o tamanho e as datas dos arquivos.
- Os dois aparelhos ficam com as mesmas chaves de conteúdo.

### Gravação do backup

1. Pedir o PIN antes de criar ou trocar o código. Mostrar o código em tela com
   `FLAG_SECURE`, sem clipboard, e pedir que o usuário o digite de volta.
2. Escolher a pasta por SAF. O seletor em tela cheia pode disparar o bloqueio
   automático "Imediatamente" (ADR 0019, D1); a escolha precisa sobreviver ao
   desbloqueio, já que a pasta não é conteúdo do Vault.
3. Impedir importação e exclusão durante a cópia.
4. Copiar os objetos ausentes e conferir cada um relendo o destino.
5. Copiar o banco com nome novo, depois o slot e, **por último**, o manifesto.
   Um backup sem manifesto válido é incompleto. O anterior continua
   utilizável até o novo ser confirmado.
6. Só então remover o que ficou sem uso (B7).

O bloqueio cancela a cópia. Como os objetos são imutáveis, a execução seguinte
continua de onde parou.

### Restauração

1. Na tela de primeiro acesso, "Restaurar backup": pasta e código.
2. Validar manifesto, versão, slot e espaço livre antes de copiar. Esquema
   mais novo que o do app é recusado; mais antigo passa pelas migrações.
3. Copiar para uma área de preparo privada, ainda cifrada. Decifrar cada
   objeto em memória e comparar com o SHA-256 do banco.
4. Limpar `import_operations`: as URIs são do aparelho antigo e nunca podem
   gerar pedido de exclusão.
5. Criar `K_pin` nova e um novo PIN. **Gravar `pin.slot` por último:** ele é o
   que define o Vault como inicializado. A biometria é ativada de novo.
6. Interrupção antes do passo 5 volta ao primeiro acesso; o preparo é retomado
   ou descartado. Objeto corrompido é relatado e não impede restaurar o resto.

A pasta de backup nunca é alterada pela restauração.

### Etapas

1. **Spike e ADR 0022.** Medir no aparelho a cópia do banco (B5) e o
   desempenho do SAF com milhares de arquivos, com dados de teste. Escrever a
   proposta e **aguardar aprovação**.
2. **Código e slot.** Geração, codificação e verificação do código; slot de
   backup; vetor dourado do formato v1, como em `app/src/test/resources/crypto/`.
3. **Gravação.** Porta de armazenamento testável na JVM, implementação SAF,
   cópia incremental e confirmação pelo manifesto.
4. **Restauração.** Preparo, validação e criação do Vault a partir de um
   payload existente em `VaultKeyManager`.
5. **UI.** Backup em Configurações, com data do último e progresso;
   restauração no primeiro acesso. Rever os textos "sem backup"
   (`setup_warning_*`, `unrecoverable_*`, `settings_about_no_backup`).
6. **Testes, documentação e versão 1.2.0.**
7. **Ensaio de restauração** (ver abaixo).

### Testes

- **JVM:** código errado ou com erro de digitação; slot adulterado, truncado
  ou de versão desconhecida; backup interrompido em cada passo mantém o
  anterior; incremental não recopia; restauração interrompida em cada passo;
  esquema antigo e novo; espaço insuficiente.
- **Aparelho:** ciclo completo com pastas, fotos e vídeos, comparando os
  hashes; pasta removida no meio; bloqueio durante a cópia; busca por conteúdo
  em claro, PIN e código na pasta de backup, nos arquivos do app e no logcat.
- **Ensaio, com o usuário:** backup do Vault real para um pendrive e
  restauração em outro aparelho ou, na falta dele, no app debug, que convive
  com o release. Comparar contagens e abrir amostras. A suíte instrumentada
  apaga o Vault do debug, então não pode rodar durante o ensaio.

### Critérios de aceite

- Restauração real concluída, com contagens, pastas e hashes iguais.
- Backup interrompido nunca inutiliza o anterior.
- Nada em claro na pasta de backup, incluindo nomes de pastas e datas.
- Sem o código, nenhum conteúdo abre.
- Manifesto sem permissão nova e `allowBackup="false"` mantido.
- As duas verificações Gradle da Atividade 1 verdes.

### Fora do escopo

Nuvem, backup agendado, transferência direta entre aparelhos, mesclar Vaults,
restaurar itens avulsos.

---

## Antes de resetar o aparelho

1. Fazer um backup novo depois da última importação.
2. Ensaiar a restauração.
3. Guardar uma cópia da pasta **fora do aparelho**: o reset apaga a memória
   interna.
4. Guardar o código fora do aparelho e separado da pasta.
5. Ter o APK assinado do Vault à mão.
