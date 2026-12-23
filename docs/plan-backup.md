# Plano — Backup criptografado e restauração (Atividade 2)

**Criado em:** 2026-12-23, sobre a versão 1.1.0 (`05ea9bc`).
**Resultado:** versão 1.2.0 (`versionCode` 4), ADR 0022.
**Execução:** 10 sessões independentes. Cada uma começa sem contexto da
anterior e termina com `main` verde e um commit.

**Até a S10 terminar com uma restauração testada, resetar o aparelho ou
desinstalar o app apaga o Vault definitivamente.**

## Andamento

| Sessão | Entrega | Depende de | Precisa do usuário | Estado |
|---|---|---|---|---|
| S1 | Spike no aparelho e ADR 0022 | — | Pendrive, escolha de pasta, **aprovação** | Pendente |
| S2 | Código de recuperação e slot de backup | S1 | — | Pendente |
| S3 | Motor de gravação (JVM) | S2 | — | Pendente |
| S4 | Destino SAF e gravação no aparelho | S3 | Escolha de pasta, retirada do pendrive | Pendente |
| S5 | Restauração: preparo e validação | S3 | — | Pendente |
| S6 | Restauração: promoção e portão | S5 | — | Pendente |
| S7 | UI de backup em Configurações | S4, S6 | Roteiro manual curto | Pendente |
| S8 | UI de restauração e textos "sem backup" | S6, S7 | Roteiro manual curto | Pendente |
| S9 | Verificação integral, documentação e release 1.2.0 | S8 | Senha da chave de assinatura | Pendente |
| S10 | Ensaio de restauração com o Vault real | S9 | Pendrive, código, segundo aparelho se houver | Pendente |

S4 e S5 podem trocar de ordem. A UI de backup só aparece depois de a
restauração existir no código (S6). Nenhum release sai entre S2 e S9.

## Como executar uma sessão

Pedido sugerido: **"execute a sessão SN de `docs/plan-backup.md`"**.

1. Ler `CLAUDE.md`, este arquivo até "Contrato comum" e **só a seção da
   sessão**, mais o que ela lista em "Ler antes". Da S2 em diante, também o
   ADR 0022, que prevalece sobre este plano onde divergirem.
2. Conferir que as dependências estão concluídas na tabela, que `git status`
   está limpo e ler a última entrada do "Registro de passagem".
3. Apresentar objetivo, arquivos e riscos. Seguir sem esperar, exceto na S1 ou
   se surgir uma decisão de segurança ou arquitetura fora do ADR 0022: nesse
   caso, parar e apresentar opções.
4. Implementar só o escopo da sessão, com os testes.
5. Rodar as verificações da sessão. Toda sessão com código roda
   `./gradlew spotlessCheck check assembleRelease`; as marcadas com
   **[aparelho]** rodam também `./gradlew connectedDebugAndroidTest`, que apaga
   o Vault do debug e desinstala o app (`installDebug` antes de pedir um teste
   manual).
6. Atualizar a tabela "Andamento" e o "Registro de passagem", no mesmo commit
   do código, e apresentar o relatório de `CLAUDE.md`.

**Se a sessão não couber:** parar num ponto que compile e passe nos testes,
marcar "Parcial" e registrar o que falta. Não deixar código quebrado nem
antecipar a sessão seguinte.

---

## Objetivo

Gravar o Vault inteiro, cifrado, numa pasta escolhida pelo usuário (pendrive,
cartão SD ou pasta depois copiada para um PC) e restaurá-lo num app recém
instalado, no mesmo aparelho ou em outro com Android 13+ e arm64.

**Fora do escopo:** nuvem, backup agendado, transferência direta entre
aparelhos, mesclar Vaults, restaurar itens avulsos.

**Por que não precisa recriptografar.** As mídias são cifradas pelo keyset
Tink, que não depende do aparelho; só `K_pin` e `K_bio` dependem. O
`KeyPayload` (chave do banco e keyset) ganha um terceiro slot, aberto por um
código de recuperação. Os objetos são copiados como estão, com o mesmo nome
físico, ao qual a autenticação de cada um está vinculada (ADR 0008, D5).

**Regra que muda.** A spec define "sem backup" (cabeçalho, 1.1, 1.2) e "não
criar uma porta dos fundos de recuperação" (2.4). O backup proposto é manual,
local e cifrado; nuvem e backup automático do Android continuam proibidos. O
código é um segundo segredo com acesso total ao conteúdo do backup, e isso
precisa ser aceito explicitamente no ADR 0022.

## Decisões do ADR 0022

São recomendações, **não aprovações**. A aprovação acontece na S1.

| # | Decisão | Recomendação | Alternativas |
|---|---|---|---|
| B1 | Formato | Pasta com os objetos cifrados; os próximos backups copiam só os novos | Arquivo único: mais fácil de mover, mas refaz tudo a cada vez |
| B2 | Segredo | Código aleatório de 128 bits gerado pelo app, com dígitos de verificação | Senha do usuário: exige KDF forte (Argon2id, dependência nova) e depende da qualidade da senha. O PIN não serve: 10^6 combinações testáveis fora do aparelho |
| B3 | Slot de backup | Chave derivada do código por HKDF-SHA256 e payload selado com AES-256-GCM, com cabeçalho versionado como AAD; primitivas do JCA/Tink | PBKDF2 já existente: custo sem ganho com 128 bits de entropia |
| B4 | Código nos próximos backups | Guardar o slot já selado em `app_settings` e reutilizá-lo; o app não guarda o código. "Gerar novo código" cria outro slot | Pedir o código a cada backup |
| B5 | Cópia do banco | Definir na S1: cópia do arquivo sob transação de escrita ou `VACUUM INTO` | Exportar os metadados em formato próprio |
| B6 | Miniaturas | Não copiar; são regeneradas sob demanda (ADR 0013, D6) | Copiar: navegação mais rápida após restaurar, com o dobro de arquivos |
| B7 | Itens excluídos do Vault | Removidos do backup depois de o novo ser confirmado | Manter para sempre no backup |
| B8 | Quando restaurar | Só com o app sem Vault, no primeiro acesso | Mesclar com um Vault existente |
| B9 | Promoção do Vault restaurado | Montar o Vault completo, com `pin.slot`, em `noBackupFilesDir/vault-restore/` e trocá-lo por um único `rename` de diretório | Mover por partes com um marcador de restauração lido pelo portão |
| B10 | Autenticidade do manifesto | HMAC-SHA256 com chave derivada da chave do banco por HKDF e rótulo próprio; em claro só a versão do formato | Manifesto sem autenticação: quem altera a pasta pode trocar o banco por um antigo sem ser notado |
| B11 | Importação e exclusão durante o backup | Trava exclusiva nova, usada por importação, exclusão, exportação com remoção e backup | Tolerar exclusões durante a cópia e refazer a lista no fim |
| B12 | Bloqueio e segundo plano | Bloquear cancela o backup; sair do app cancela a restauração e o código é pedido de novo. O que já foi copiado é aproveitado. Tela ligada durante a cópia | Serviço em primeiro plano: exige permissão nova e chaves em memória com o Vault bloqueado |
| B13 | Arquivo acima de 4 GiB em FAT32 | Falhar com mensagem que sugere exFAT, sem confirmar o backup | Dividir objetos em partes: mais um formato para manter |
| B14 | Rotação da chave de conteúdo | Guardar com o slot os IDs das chaves do keyset; se divergirem dos atuais, exigir código novo | Ignorar: um slot antigo abriria um backup com objetos ilegíveis |

B9 a B14 não estavam no plano original. Motivos, verificados no código:

- **B9.** `VaultAccess.detectPresence` trata "banco presente, `pin.slot`
  ausente" como irrecuperável, tela sem saída. Gravar `pin.slot` por último no
  diretório definitivo, como o plano original dizia, prenderia o usuário ali
  se o processo morresse entre os dois passos.
- **B11.** `MediaImporter.holdIdle` é um contador: impede importações, mas
  duas chamadas convivem. Um backup que só segurasse essa trava não impediria
  o `MediaDeleter` de apagar um objeto ainda não copiado.
- **B14.** `VaultKeyManager.rotateContentKey` existe e hoje não tem chamador
  em produção. O slot guardado (B4) ficaria desatualizado se passasse a ter.

**Riscos a registrar no ADR**

- Quem tiver a pasta e o código abre todo o conteúdo.
- Gerar um código novo não invalida cópias antigas da pasta.
- Sem o código, o backup não pode ser aberto.
- A pasta revela a quantidade, o tamanho e as datas dos arquivos.
- Os dois aparelhos ficam com as mesmas chaves de conteúdo.
- Trocar a pasta inteira por um backup antigo íntegro não é detectável (B10
  só cobre mistura e adulteração).
- Linhas vindas do esquema v1 não têm `contentSha256`; nelas a restauração
  confere só a autenticação e o tamanho.

## Contrato comum

Vale para todas as sessões.

- Nenhuma permissão nova; `INTERNET`, acesso amplo a armazenamento e
  `allowBackup="true"` continuam proibidos.
- Esquema do banco (v3) e formato dos objetos (v1) não mudam. Se for preciso
  mudar, parar e apresentar o motivo.
- Nada em claro sai da área privada: nem conteúdo, nem banco, nem nomes de
  pastas, datas, PIN ou código.
- Código, payload e chaves derivadas em `CharArray`/`ByteArray`, zerados após
  o uso; nunca em `toString`, log, clipboard, intent ou notificação.
- A gravação nunca altera o Vault. A restauração nunca altera a pasta de
  backup.
- **O manifesto é gravado por último.** Sem manifesto válido, o backup é
  incompleto, e o anterior continua utilizável até o novo ser confirmado.
- Erros tipados, com mensagem fixa e sem causa: exceções do SAF trazem URI.
- Nada de I/O ou criptografia na main thread; cópias em blocos.

---

## S1 — Spike e ADR 0022 [aparelho]

**Objetivo:** responder às dúvidas de plataforma com medições e obter a
aprovação de B1–B14.

**Ler antes:** ADRs 0004, 0007, 0008, 0009 (D6), 0010, 0013 (D6), 0019 (D1);
`docs/adr/0021-export-to-gallery.md` como modelo de ADR; "Fatos da plataforma"
em `docs/plan-export-and-backup.md`.

**Pedir ao usuário no início:** pendrive conectável ao aparelho, com dados que
possam ser apagados, e seu formato (FAT32/exFAT); quantidade e tamanho do Vault
real (Configurações > Armazenamento); se há outro aparelho Android 13+ arm64
para a S10.

**Medir, só com dados de teste:**

| Pergunta | Decide |
|---|---|
| Cópia do arquivo sob transação de escrita × `VACUUM INTO` no SQLCipher: a cópia abre com a mesma chave? Algum temporário fica em claro? Tempo com 5 000 linhas | B5 |
| O SAF aceita a raiz do pendrive, uma subpasta, o cartão SD? A permissão persiste após reconectar? | B1 |
| Criar, listar e reler 1 000 e 5 000 arquivos por `DocumentsContract`; pasta plana × subpastas por prefixo do nome | B1 |
| `createDocument` mantém um nome sem extensão? O que faz com nome repetido? `renameDocument` funciona no pendrive? | Troca do manifesto |
| `fsync` por `openFileDescriptor`; erro ao retirar o pendrive; erro ao passar de 4 GiB em FAT32 | B13 |
| Vazão de escrita e releitura, para estimar o backup do Vault real | B12 |
| `rename` de diretório dentro de `noBackupFilesDir`, com destino ausente, vazio e não vazio | B9 |

App-sonda temporário no scratchpad, removido do aparelho no fim, como no ADR
0021. Nada do spike entra no projeto além do ADR.

**Entrega:** `docs/adr/0022-encrypted-backup.md` com contexto, exceção à regra,
B1–B14 com opções, formato exato da pasta, do slot e do manifesto, riscos e
medições. Índice de ADRs atualizado.

**Parada obrigatória:** apresentar as decisões e **esperar a aprovação**. Só
depois marcar o ADR como "Aceita".

**Pronto quando:** cada pergunta tem resultado medido ou está registrada como
não verificada; ADR aprovado.
**Commit:** `docs(adr): add ADR 0022 for encrypted backup and restore`

---

## S2 — Código de recuperação e slot de backup

**Objetivo:** gerar, exibir, validar e usar o código para selar e abrir o
`KeyPayload`. Sem Android, sem UI, sem arquivo.

**Ler antes:** `core/security/KeyPayload.kt`, `PinSlot.kt`, `BiometricSlot.kt`,
`Pin.kt`; `core/crypto/ContentKeyset.kt`; testes `PinSlotTest` e
`FormatV1CompatibilityTest`.

**Criar em `core/security`:**

- `RecoveryCode`: 128 bits de `SecureRandom`; codificação em grupos, sem
  caracteres ambíguos; dígitos de verificação; normalização do que for
  digitado (caixa, espaços, hífens); `wipe()`.
- `BackupSlot`: formato v1 do ADR; `seal`, `open`, leitura do cabeçalho com
  limites de tamanho e IDs das chaves (B14).
- `BackupManifestKey` (ou equivalente): derivação da chave do manifesto (B10).

**Testes (JVM):** ida e volta; erro de digitação detectado antes de derivar;
código errado mas bem formado; cada byte adulterado; truncamento; versão
desconhecida; IV distinto a cada selagem; vetor de referência do HKDF; vetor
dourado do slot v1 em `app/src/test/resources/crypto/`, gerado uma vez e
imutável; `toString` sem segredo.

**Pronto quando:** testes verdes e nenhum chamador em produção.
**Commit:** `feat(backup): add recovery code and versioned backup key slot`

---

## S3 — Motor de gravação

**Objetivo:** backup incremental completo sobre uma porta de armazenamento
falsa, na JVM.

**Ler antes:** `data/media/MediaExporter.kt` (modelo de operação longa presa à
geração da sessão), `MediaDeleter.kt`, trecho de `holdIdle` e `start` em
`MediaImporter.kt`, `core/storage/VaultObjectStore.kt`,
`core/session/VaultSession.kt`, `core/database/VaultDatabaseFactory.kt`.

**Criar (pacote `data/backup`):**

- `BackupTarget`: porta com listar, criar, gravar, reler, apagar e
  sincronizar. Erros tipados: sem espaço, destino sumiu, permissão perdida,
  arquivo grande demais, E/S.
- `BackupManifest`: codificação v1 e autenticação (B10), com versão do formato
  e do esquema, nome e hash do banco e do slot, contagem e total de bytes.
- `DatabaseSnapshot`: porta e implementação do método escolhido em B5.
- `BackupWriter`: execução no escopo da aplicação, uma por vez, com estado
  observável (fase, bytes, itens) e cancelamento.
- Trava exclusiva (B11), adotada por `MediaImporter`, `MediaDeleter` e
  exportação com remoção.

**Fluxo:** conferir sessão, slot (B14) e trava → copiar o banco → listar os
objetos `READY` a partir da cópia → copiar os ausentes ou de tamanho diferente
e reler cada um → gravar banco e slot com nomes novos → **manifesto** →
limpar o que ficou sem uso (B7) → registrar a data em `app_settings`.

**Testes (JVM):** interrupção em cada passo mantém o backup anterior válido;
segunda execução não recopia; objeto truncado no destino é refeito; limpeza só
depois do manifesto e só de arquivos que o app reconhece como seus; destino
some, enche ou recusa arquivo grande; bloqueio no meio; importação e exclusão
recusadas durante o backup e vice-versa; objeto do Vault ausente ou corrompido
é relatado e não confirma como íntegro.

**Pronto quando:** todos os passos têm teste de falha; testes atuais de
importação, exclusão e exportação continuam verdes sem serem afrouxados.
**Commit:** `feat(backup): add incremental backup writer with exclusive library gate`

---

## S4 — Destino SAF e gravação no aparelho [aparelho]

**Objetivo:** ligar o motor a uma pasta real e ao banco SQLCipher real.

**Ler antes:** medições da S1 no ADR 0022; `data/media/MediaStoreSharedGallery.kt`
(isolamento da plataforma e erros sem URI); `app/AppContainer.kt`;
`testing/VaultTestRule.kt`.

**Fazer:**

- `SafBackupTarget` por `DocumentsContract`, com listagem em lote e cache dos
  IDs; `fsync` e tradução de erros conforme a S1.
- Pasta escolhida: permissão persistida, liberada ao trocar de pasta; onde
  guardar a URI conforme o ADR.
- `BackupWriter` no `AppContainer`, ainda sem tela.

**Testes (aparelho):** para rodar sem interação, um `DocumentsProvider` de
teste no APK instrumentado. Backup com foto, vídeo e pastas; incremental;
bloqueio no meio; permissão revogada; provedor falhando no meio; varredura da
pasta de backup por conteúdo, nomes de pastas, PIN e código em claro; a cópia
do banco abre com a chave e não abre sem ela; manifesto mesclado sem permissão
nova.

**Manual, pelo usuário:** backup de um Vault debug num pendrive real, com
retirada no meio e nova execução. Se a UI ainda não permitir, usar um teste
opt-in que abra o seletor.

**Pronto quando:** backup em pendrive real concluído e retomado.
**Commit:** `feat(backup): write backups to a user-selected folder through SAF`

---

## S5 — Restauração: preparo e validação

**Objetivo:** a partir de uma pasta e de um código, montar em área privada um
Vault completo e validado, sem torná-lo ativo.

**Ler antes:** `data/backup/*` da S3; `core/storage/VaultStorageLayout.kt`,
`SpacePolicy.kt`; `core/database/VaultDatabaseOpener.kt`, `VaultMigrations.kt`;
`data/media/ObjectReconciler.kt` (status `ERROR`).

**Criar em `data/backup`:**

- `BackupReader`: escolhe o manifesto válido mais recente e abre o slot.
- `RestorePreparer`: tudo em `vault-restore/` (B9), em ordem:
  1. manifesto, versão, código e autenticação;
  2. esquema mais novo que o do app é recusado; mais antigo, migrado;
  3. espaço livre para o total, com a reserva do `SpacePolicy`;
  4. cópia do banco, conferência do hash e abertura com a chave do payload;
  5. cópia dos objetos ainda cifrados, decifrando em memória para comparar
     tamanho e SHA-256;
  6. objeto ausente ou corrompido vira `ERROR` no banco e entra no relatório;
  7. **`import_operations` esvaziada:** as URIs são do aparelho antigo e nunca
     podem gerar pedido de exclusão;
  8. `thumbnailName` tratado como ausente, para regenerar (B6).
- Retomada: objetos já validados no preparo não são copiados de novo. Descarte
  explícito do preparo.

**Testes (JVM e aparelho para o banco):** interrupção em cada passo e
retomada; código errado não cria arquivo; manifesto adulterado, truncado ou
com banco de outro backup; dois manifestos, o mais novo inválido; esquemas v1,
v2, v3 e futuro; espaço insuficiente; objeto corrompido, ausente e trocado;
nomes inválidos ou com caminho na pasta são ignorados; a pasta de backup fica
byte a byte igual.

**Pronto quando:** ciclo gravar → preparar tem contagens, pastas e hashes
iguais, e o Vault ativo não muda em nenhum teste.
**Commit:** `feat(backup): stage and validate a vault restored from a backup`

---

## S6 — Restauração: promoção e portão [aparelho]

**Objetivo:** transformar o preparo no Vault ativo, com PIN novo, sem nenhum
instante em que uma interrupção deixe o app preso.

**Ler antes:** ADR 0009 (D6), ADR 0022 (B9); `core/security/VaultKeyManager.kt`,
`KeystoreSlotKeyStore`; `core/session/VaultAccess.kt` (`detectPresence`,
`createVault`, `publish`), `VaultGateways.kt`; `AutoLock.onStop`.

**Fazer:**

- `VaultKeyManager`: criar `K_pin` e gravar `pin.slot`, dentro do preparo, a
  partir de um payload existente. Mesma verificação de `create`; biometria e
  tentativas começam zeradas.
- Promoção por um `rename` de diretório, com `fsync` do diretório pai. O destino
  só pode ser removido antes se não contiver slot, banco nem objetos.
- `VaultAccess`: restaurar sob `presenceMutex`, só com presença `ABSENT`;
  depois da promoção, abrir a sessão e publicar o portão. Preparo existente sem
  Vault continua sendo primeiro acesso, com opção de retomar ou descartar.
- Sair do app durante a restauração zera payload e código (B12).

**Testes:** morte do processo antes e depois de cada passo leva a primeiro
acesso ou a Vault utilizável, **nunca a irrecuperável**; `K_pin` órfã
substituída; restauração recusada com Vault existente; o PIN novo abre e o
antigo não; bloqueio durante a promoção. No aparelho: ciclo completo com
Keystore e SQLCipher reais; abrir foto, tocar vídeo, regenerar miniatura,
importar, exportar e excluir depois de restaurar; a manutenção de órfãos não
apaga objetos restaurados.

**Pronto quando:** ciclo completo automatizado no aparelho, com hashes iguais.
**Commit:** `feat(backup): promote a restored vault atomically and unlock it`

---

## S7 — UI de backup [aparelho]

**Objetivo:** criar o código, escolher a pasta e fazer backup por
Configurações.

**Ler antes:** `feature/settings/*` (em especial `PinChangeFlow`),
`feature/export/ExportDialogs.kt` (progresso e resultado na raiz da área
desbloqueada, `SecureOn`, `keepScreenOn`), ADR 0019 (D1).

**Fazer (pacote `feature/backup`):**

- Entrada "Backup" em Configurações: data do último, pasta e ação principal.
- Primeiro backup ou "Gerar novo código": pedir o PIN pelo
  `PinAttemptLimiter`, mostrar o código em tela protegida e exigir que ele seja
  digitado de volta. O slot só é guardado depois disso.
- Avisos: guardar o código fora do aparelho e separado da pasta; código novo
  não invalida cópias antigas.
- Seletor de pasta: com "Imediatamente", abri-lo bloqueia o Vault. A escolha
  sobrevive ao desbloqueio; o código exibido, não.
- Progresso com cancelamento, tela ligada, resultado com contagens e mensagens
  por tipo de erro (sem espaço, pendrive retirado, FAT32).

**Testes:** ViewModels na JVM, inclusive bloqueio em cada etapa; no aparelho,
fluxo com o provedor de teste, `FLAG_SECURE` também nos diálogos, código
ausente do logcat, da árvore de arquivos e do estado salvo; extensão de
`SecretExposureTest`.

**Manual, pelo usuário:** criar o código e fazer backup num pendrive com
bloqueio "Imediatamente".

**Pronto quando:** roteiro manual aprovado.
**Commit:** `feat(backup): add backup screen, recovery code flow and progress`

---

## S8 — UI de restauração e textos [aparelho]

**Objetivo:** restaurar pelo primeiro acesso e corrigir tudo que diz "sem
backup".

**Ler antes:** `feature/setup/*`, `feature/lock/UnrecoverableScreen.kt`,
`feature/backup/*`, `res/values/strings.xml`.

**Fazer:**

- "Restaurar backup" na primeira tela: pasta → código → resumo (data, itens,
  espaço) → cópia com progresso → PIN novo e confirmação → resultado, com os
  itens que não puderam ser restaurados → oferta de biometria.
- Preparo interrompido: oferecer retomar ou descartar.
- Textos: `setup_warning_*`, `unrecoverable_*`, `settings_about_no_backup`. As
  telas irrecuperáveis passam a explicar que, com backup e código, é possível
  limpar os dados do app e restaurar, e que limpar sem backup apaga tudo.

**Testes:** ViewModel com cada erro da S5; voltar e sair em cada etapa; código
com erro de digitação; preparo retomado e descartado; no aparelho, fluxo
completo pela UI com o provedor de teste.

**Manual, pelo usuário:** backup do Vault debug, limpar os dados do debug e
restaurar do pendrive.

**Pronto quando:** roteiro manual aprovado e busca por "backup" e "recupera"
em `strings.xml` sem texto desatualizado.
**Commit:** `feat(backup): restore a backup from the first access flow`

---

## S9 — Verificação integral e release 1.2.0 [aparelho]

**Objetivo:** fechar a versão que será usada no ensaio.

**Ler antes:** `docs/release.md`, `README.md`, spec, "Critérios de aceite"
abaixo.

**Fazer:**

- Teste opt-in de volume: 5 000 itens e um arquivo acima de 2 GiB, com tempo e
  memória do backup e da restauração.
- Revisar o diff completo desde `05ea9bc` quanto a segredos, logs, caminhos em
  exceções e trabalho na main thread.
- Release minificado: conferir que o R8 não removeu nem quebrou o fluxo.
- Documentação: spec (cabeçalho, 1.1, 1.2, 2.4, novo RF-13, risco 6),
  `README.md` (estado, estrutura, limites, testes opt-in), `CLAUDE.md`,
  `docs/release.md` (versão, guarda da chave), índice de ADRs e resultados no
  ADR 0022.
- `versionCode` 4, `versionName` 1.2.0. O usuário roda
  `bash signing/release.sh --install`: a senha é digitada só por ele.

**Pronto quando:** as duas verificações Gradle verdes, APK assinado conferido
e instalado por cima da 1.1.0, com o Vault real abrindo normalmente.
**Commit:** `chore(release): release 1.2.0 with encrypted backup and restore`

---

## S10 — Ensaio de restauração

**Objetivo:** provar que o Vault real volta. Sem isso a Atividade 2 não está
concluída.

**Não rodar a suíte instrumentada durante o ensaio:** ela apaga o Vault do
debug.

**Roteiro, com o usuário:**

1. Backup do Vault real (1.2.0) para o pendrive. Anotar contagens de fotos,
   vídeos e pastas.
2. Restaurar em outro aparelho com o APK assinado. Na falta dele, no app debug
   deste aparelho, que convive com o release.
3. Comparar contagens e pastas; abrir fotos, tocar vídeos com seek, incluindo
   os mais antigos e o maior.
4. Importar um item no Vault real, repetir o backup e conferir que foi
   incremental.
5. Copiar a pasta para um PC, de volta para um pendrive, e restaurar dessa
   cópia: prova que a pasta sobrevive a uma cópia comum.
6. Apagar o Vault restaurado de teste. No debug, isso importa mais: o app é
   depurável, e o conteúdo real não deve ficar nele.

**Falhou algo:** registrar, corrigir numa sessão própria, publicar 1.2.1 e
repetir o ensaio.

**Pronto quando:** critérios de aceite conferidos e resultado registrado no
ADR 0022. Encerrar o plano na tabela e em `CLAUDE.md`.
**Commit:** `docs(backup): record the restore rehearsal and close the backup plan`

---

## Critérios de aceite

- Restauração real concluída, com contagens, pastas e hashes iguais.
- Backup interrompido nunca inutiliza o anterior.
- Restauração interrompida nunca deixa o app sem saída.
- Nada em claro na pasta de backup, incluindo nomes de pastas e datas.
- Sem o código, nenhum conteúdo abre.
- Manifesto sem permissão nova e `allowBackup="false"` mantido.
- `./gradlew spotlessCheck check assembleRelease` e
  `./gradlew connectedDebugAndroidTest` verdes.

## Antes de resetar o aparelho

1. Fazer um backup novo depois da última importação.
2. Ter o ensaio (S10) concluído.
3. Guardar uma cópia da pasta **fora do aparelho**: o reset apaga a memória
   interna.
4. Guardar o código fora do aparelho e separado da pasta.
5. Ter o APK assinado do Vault à mão.

## Registro de passagem

Uma entrada por sessão, a mais recente primeiro, com no máximo 10 linhas: o que
ficou pronto, desvios em relação ao plano, nomes reais das classes se mudaram,
pendências e o que a próxima sessão precisa saber. Decisões vão para o ADR, não
para cá.

- **2026-12-23 — plano.** Modulado a partir da Atividade 2 de
  `docs/plan-export-and-backup.md`. Nenhum código. Próxima: S1.
