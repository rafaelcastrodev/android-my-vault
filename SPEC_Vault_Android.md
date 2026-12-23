# Especificação do Projeto --- Vault Android

**Versão:** 1.0\
**Data:** 17/12/2026\
**Status:** Especificação inicial para implementação\
**Plataforma:** Android\
**Perfil de uso:** aplicativo pessoal, um único
aparelho, sem nuvem e sem backup.

------------------------------------------------------------------------

## 1. Visão geral

Desenvolver um aplicativo Android nativo que funcione como uma galeria
privada de fotos e vídeos. O usuário poderá importar mídias existentes
no aparelho para um espaço privado e criptografado, organizá-las em
pastas internas e visualizá-las/reproduzi-las dentro do próprio
aplicativo.

Após a importação bem-sucedida, o aplicativo deverá solicitar a exclusão
do arquivo original da área compartilhada do Android. A mídia deverá
permanecer acessível pelo Vault, mas não como arquivo comum na galeria
ou em outros aplicativos.

O aplicativo não terá contas, backend, sincronização, anúncios,
telemetria ou backup em nuvem.

### 1.1 Objetivos principais

1.  Armazenar fotos e vídeos em espaço privado do aplicativo.
2.  Criptografar os arquivos em repouso.
3.  Proteger as chaves usando Android Keystore.
4.  Permitir navegação em galeria unificada de fotos e vídeos.
5.  Reproduzir vídeos e visualizar imagens sem exportá-los
    permanentemente.
6.  Criar pastas virtuais para organização.
7.  Carregar a biblioteca incrementalmente, sem buscar/descriptografar
    toda a coleção de uma vez.
8.  Excluir os originais compartilhados somente depois de verificar a
    importação.
9.  Funcionar offline e sem backup automático.

### 1.2 Não objetivos

-   Sincronização entre dispositivos.
-   Login, cadastro ou múltiplos perfis.
-   Servidor, API ou banco remoto.
-   Backup ou recuperação em nuvem.
-   Compartilhamento automático com outros aplicativos.
-   Edição ou edição avançada de fotos/vídeos.
-   Promessa de apagamento forense ou sobrescrita física garantida.
-   Proteção contra aparelho comprometido, root, malware com privilégios
    elevados ou extração física avançada.

------------------------------------------------------------------------

## 2. Princípios e limites de segurança

### 2.1 Regra de armazenamento

A cópia operacional de cada mídia deve residir no diretório privado
interno do aplicativo, em formato criptografado. Não armazenar originais
descriptografados em diretórios públicos, MediaStore, Downloads, cache
compartilhado ou armazenamento externo.

### 2.2 Limite da exclusão do original

O Android controla o acesso e a exclusão de mídias compartilhadas. O
aplicativo deve usar as APIs oficiais e solicitar a autorização
necessária ao usuário.

-   Usar Android Photo Picker ou Storage Access Framework para seleção.
-   Para exclusão de mídias gerenciadas pelo MediaStore, usar
    `MediaStore.createDeleteRequest()` quando aplicável e suportado.
-   Tratar a exclusão como uma operação autorizada pelo usuário, não
    como uma garantia silenciosa.
-   Verificar o resultado da operação.
-   Informar claramente arquivos que não puderam ser excluídos.
-   Não afirmar que foram removidas cópias em Google Fotos, serviços de
    nuvem, lixeiras de outros aplicativos, backups anteriores, cópias em
    mensageiros ou caches de terceiros.
-   Não prometer sobrescrita física segura em flash/UFS; o sistema de
    arquivos e o controlador de armazenamento estão fora do controle do
    aplicativo.

### 2.3 Criptografia

-   Usar criptografia autenticada AES-256-GCM para conteúdo.
-   Gerar nonce/IV único por operação de criptografia; nunca reutilizar
    nonce com a mesma chave.
-   Usar uma chave de dados aleatória (DEK) para criptografar mídias.
-   Proteger a DEK por uma chave de proteção armazenada no Android
    Keystore, ou usar envelope encryption equivalente bem documentada.
-   Não armazenar chaves ou PIN em texto puro.
-   Não implementar algoritmos criptográficos próprios.
-   Usar bibliotecas/API criptográficas mantidas e revisar
    cuidadosamente a estratégia de derivação/proteção do PIN.
-   Definir política de rotação/versionamento de chaves e formato dos
    arquivos desde o início.

### 2.4 PIN e biometria

-   O PIN não deve ser usado diretamente como chave AES.
-   A biometria deve desbloquear uma operação criptográfica protegida
    pelo Android Keystore, quando possível.
-   Definir o comportamento para biometria indisponível, removida ou
    alterada.
-   Não criar uma porta dos fundos de recuperação: sem backup, perda da
    chave pode significar perda definitiva dos arquivos.
-   Considerar limite progressivo de tentativas e atraso entre
    tentativas. Não alegar que isso impede ataques offline se o material
    de verificação puder ser extraído.
-   A política de autenticação deve ser documentada e testada nos
    aparelhos-alvo.

### 2.5 Superfície de exposição

-   Aplicar `FLAG_SECURE` nas telas sensíveis para reduzir screenshots e
    captura por tarefas recentes.
-   Excluir o conteúdo do Vault de backups Android e transferência de
    dispositivo por configuração explícita no manifesto e regras de
    backup aplicáveis à versão-alvo.
-   Não solicitar permissão `INTERNET`; verificar que nenhuma
    dependência adicione uso de rede.
-   Não registrar nomes de arquivos, caminhos, metadados privados,
    conteúdo ou chaves em logs.
-   Evitar conteúdo sensível em notificações, clipboard, intents e
    analytics.
-   Limpar buffers e recursos em memória quando possível, reconhecendo
    que a linguagem/runtime não garante apagamento perfeito de todas as
    cópias em RAM.
-   Não expor arquivos por `FileProvider` ou URI compartilhável, exceto
    se uma futura funcionalidade de exportação explícita for aprovada.

------------------------------------------------------------------------

## 3. Plataforma e tecnologias

### 3.1 Stack preferencial

-   Kotlin.
-   Jetpack Compose para interface.
-   AndroidX Activity / Lifecycle / Navigation conforme necessário.
-   Room para metadados locais.
-   Paging 3 para paginação.
-   `LazyVerticalGrid` ou `LazyColumn` do Compose para apresentação
    incremental.
-   Android Photo Picker para seleção de fotos/vídeos; Storage Access
    Framework como alternativa para fontes/documentos que não estejam
    disponíveis no Photo Picker.
-   MediaStore para consultar/solicitar exclusão de itens compartilhados
    quando aplicável.
-   Android Keystore para proteção de chaves.
-   AndroidX Biometric para autenticação biométrica.
-   Android Media3 / ExoPlayer para vídeo.
-   Coil (ou solução equivalente mantida) para imagens, com integração
    de carregamento que não persista conteúdo descriptografado em cache
    público.
-   WorkManager somente se necessário para tarefas persistentes;
    importação deve ter estado recuperável e não depender de execução
    irrestrita em background.

### 3.2 Decisões de implementação

-   Usar versões estáveis e compatíveis das bibliotecas no momento da
    implementação; não fixar versões antigas sem motivo.
-   Definir `minSdk` e `targetSdk` com base no aparelho Android de
    desenvolvimento e nas exigências atuais da Play Store, mesmo que o
    app seja instalado localmente.
-   Priorizar APIs modernas e evitar permissões amplas de armazenamento.
-   Não usar root, acessibilidade ou permissões especiais para tentar
    contornar o modelo de segurança Android.
-   Manter arquitetura modular por camadas, sem criar módulos Gradle
    excessivos antes de haver necessidade.

### 3.3 Organização lógica sugerida

Pode começar como um único módulo `app`, organizado em pacotes por
responsabilidade:

-   `core/crypto`
-   `core/storage`
-   `core/database`
-   `core/security`
-   `data/media`
-   `data/folder`
-   `domain/model`
-   `domain/repository`
-   `domain/usecase`
-   `feature/lock`
-   `feature/gallery`
-   `feature/viewer`
-   `feature/video`
-   `feature/folders`
-   `feature/import`
-   `feature/settings`

Extrair módulos Gradle separados apenas quando houver benefício claro.

------------------------------------------------------------------------

## 4. Requisitos funcionais

### RF-01 --- Primeiro acesso e configuração

-   No primeiro uso, orientar o usuário a criar um PIN.
-   Oferecer habilitação de biometria se o dispositivo suportar.
-   Explicar que não existe recuperação em nuvem e que a perda das
    chaves pode tornar os arquivos irrecuperáveis.
-   Não criar conta.

### RF-02 --- Desbloqueio

-   Exigir autenticação ao abrir o app ou retornar após o período de
    bloqueio configurado.
-   Permitir PIN e biometria, se habilitada.
-   Bloquear novamente ao enviar o app para segundo plano, conforme
    política configurável e segura.
-   Exibir erro genérico; não revelar informações internas.

### RF-03 --- Importação de mídias

-   Permitir selecionar uma ou várias fotos e vídeos.
-   Aceitar formatos suportados pelo Android e identificar MIME type
    real.
-   Copiar o conteúdo selecionado para armazenamento privado.
-   Criptografar durante a cópia, preferencialmente em fluxo, sem
    carregar o arquivo inteiro na RAM.
-   Calcular hash de integridade durante a leitura e validar a cópia
    criptografada por leitura/verificação autenticada.
-   Registrar estado da importação para recuperação após encerramento
    inesperado.
-   Não excluir o original antes da confirmação de integridade e
    persistência dos metadados.
-   Após validação, solicitar exclusão do original.
-   Apresentar resultado por item: importado e original excluído;
    importado, mas original não excluído; falha na importação.
-   Se a importação falhar, manter o original intacto e limpar de forma
    segura os arquivos parciais do Vault.

### RF-04 --- Galeria unificada

-   Exibir fotos e vídeos juntos por padrão.
-   Mostrar miniatura, tipo de mídia e data.
-   Ordenar por data original quando disponível, com fallback para data
    de importação.
-   Oferecer ordenação mais recente/mais antiga.
-   Não exigir que o usuário abra pastas para encontrar mídias.
-   Distinguir visualmente vídeos de imagens.

### RF-05 --- Pastas virtuais

-   Criar, renomear e excluir pastas.
-   Listar conteúdo de uma pasta.
-   Mover um ou vários itens entre pastas.
-   Permitir mídia sem pasta (raiz/todas as mídias).
-   A galeria "Todas as mídias" deve incluir itens de todas as pastas.
-   Excluir uma pasta não deve excluir suas mídias: os itens retornam
    para "sem pasta", após confirmação.
-   Evitar duplicação física ao mover itens; alterar apenas a referência
    `folderId` no banco.

### RF-06 --- Visualizador de imagens

-   Abrir imagem em tela cheia.
-   Navegar para anterior/próxima por gesto horizontal.
-   Zoom por pinça e pan.
-   Carregar a imagem sob demanda.
-   Não criar cópia descriptografada permanente.
-   Tratar orientação e metadados de rotação.
-   Fechar e liberar recursos ao sair.

### RF-07 --- Player de vídeo

-   Reproduzir dentro do aplicativo.
-   Controles de play/pause, seek, duração, volume e tela cheia.
-   Suportar formatos/codecs disponíveis no dispositivo, apresentando
    mensagem clara quando incompatível.
-   Usar leitura incremental/descriptografia em fluxo; não carregar
    vídeo inteiro na RAM.
-   Não criar arquivo temporário descriptografado permanente.
-   Interromper e liberar recursos ao sair do player.

### RF-08 --- Paginação e desempenho

-   Usar Room + Paging 3 para carregar metadados em páginas.
-   Tamanho inicial de página sugerido: 40 itens, ajustável após testes.
-   Buscar próxima página conforme aproximação do fim da lista.
-   Descriptografar/carregar apenas miniaturas visíveis ou próximas da
    viewport.
-   Limitar cache em memória.
-   Nunca consultar e materializar toda a biblioteca para montar a tela
    inicial.
-   Usar chaves estáveis de item no Compose.
-   Não executar descriptografia pesada na thread principal.
-   Evitar consultas N+1; carregar dados de pasta e mídia de forma
    eficiente.

### RF-09 --- Miniaturas

-   Gerar miniatura durante a importação, sem manter imagem desprotegida
    em diretório público.
-   Criptografar miniaturas separadamente ou no mesmo envelope de
    segurança, com nonce exclusivo.
-   Armazenar miniaturas no diretório privado.
-   Carregar miniaturas sob demanda.
-   Se miniatura estiver ausente/corrompida, gerar novamente a partir do
    original criptografado, se possível.
-   Não permitir que bibliotecas de imagem gravem cache em diretório
    compartilhado.
-   Documentar e testar o comportamento de cache em disco e memória da
    biblioteca escolhida.

### RF-10 --- Exclusão dentro do Vault

-   Permitir excluir uma ou várias mídias.
-   Solicitar confirmação.
-   Remover metadados e arquivos criptografados associados.
-   Remover miniaturas e resíduos temporários controlados pelo app.
-   Explicar que exclusão lógica/remoção de arquivo não equivale a
    sobrescrita forense garantida em armazenamento flash.

### RF-11 --- Configurações

-   Alterar PIN com autenticação atual.
-   Habilitar/desabilitar biometria.
-   Configurar bloqueio automático.
-   Exibir versão do app e informações de armazenamento, sem revelar
    caminhos internos.
-   Exibir aviso sobre perda definitiva de dados em caso de
    desinstalação, perda de chave ou dano ao aparelho.

------------------------------------------------------------------------

## 5. Requisitos não funcionais

-   Interface em português brasileiro inicialmente.
-   Interface escura como padrão, salvo decisão posterior.
-   Layout adaptável a diferentes tamanhos de tela.
-   Acessibilidade básica: descrições de ícones, contraste e alvos de
    toque adequados.
-   Fluidez em bibliotecas grandes; evitar operações pesadas na UI
    thread.
-   Nenhuma dependência de rede em runtime.
-   Nenhum log contendo dados privados.
-   Estados de erro claros e recuperáveis.
-   Importação resiliente a interrupções.
-   Testes unitários para criptografia, repositórios e estados de
    importação.
-   Testes instrumentados para fluxo Android de seleção/exclusão,
    biometria e reprodução.
-   Compatibilidade com rotação/orientação e ciclo de vida Android.

------------------------------------------------------------------------

## 6. Modelo de dados inicial

O modelo final deve ser revisado antes da primeira migração Room.

> **Implementado no M2 (esquema v1, ADR 0007); esquema v2 no M6 (ADR
> 0011).** O banco inteiro é cifrado
> pelo SQLCipher; por isso os campos abaixo ficam em colunas sem criptografia
> por campo dentro dele (o "protegido" da versão inicial desta seção é
> atendido pela cifra do banco). Nenhuma coluna guarda nome, caminho ou URI
> original da mídia.

### Folder (`folders`)

-   `id`: UUID v4, chave primária.
-   `name`: nome exibido (NFC, sem espaços nas pontas, 1–64 caracteres).
-   `nameKey`: chave de unicidade case-insensitive (minúsculas Unicode),
    índice único.
-   `createdAt`, `updatedAt`: timestamp (epoch ms).

### MediaItem (`media_items`)

-   `id`: UUID v4, chave primária.
-   `folderId`: opcional, chave estrangeira para Folder com `ON DELETE SET
    NULL` (excluir a pasta deixa a mídia sem pasta).
-   `objectName`: nome físico aleatório (128 bits em hex), único.
-   `thumbnailName`: nome físico aleatório da miniatura, único, opcional.
-   `mimeType`.
-   `mediaKind`: IMAGE ou VIDEO.
-   `fileSize`.
-   `originalDate`: opcional.
-   `importedAt`: data de importação.
-   `sortDate`: `originalDate ?: importedAt`, indexado (também com
    `folderId`) para paginação por keyset.
-   `durationMs`: opcional, para vídeo.
-   `width`, `height`: opcionais.
-   `encryptionVersion`: versão do formato criptográfico.
-   `status`: READY ou ERROR (o andamento da importação fica em
    ImportOperation).
-   `contentSha256`: SHA-256 do texto claro, opcional (nulo em linhas do
    esquema v1), índice único usado na deduplicação. Adicionado no M6
    (esquema v2, migração v1→v2, ADR 0011).

### ImportOperation (`import_operations`)

-   `id`: UUID v4.
-   `sourceUri`: temporário; anulado na mesma transação em que a operação
    chega a estado terminal (COMPLETED, ORIGINAL_REMAINS, FAILED), com
    varredura de limpeza para linhas terminais remanescentes.
-   `mediaItemId`: opcional, chave estrangeira para MediaItem com `ON
    DELETE SET NULL`.
-   `status`: SELECTED, COPYING, ENCRYPTING, VERIFYING,
    READY_TO_DELETE_ORIGINAL, ORIGINAL_DELETE_REQUESTED, COMPLETED,
    ORIGINAL_REMAINS, FAILED. Transições permitidas no ADR 0007.
-   `createdAt`, `updatedAt`.
-   `errorCode`: código interno (`[A-Z][A-Z0-9_]*`), sem caminho ou
    conteúdo sensível. Usados desde o M6: `SOURCE_UNREADABLE`,
    `UNSUPPORTED_TYPE`, `STORAGE_FULL`, `VALIDATION_FAILED`,
    `STORAGE_ERROR`, `INTERNAL_ERROR`, `CANCELLED`, `INTERRUPTED`. Desde
    o M7 (ADR 0012, sem migração), motivos de ORIGINAL_REMAINS:
    `ORIGINAL_KEPT`, `DELETE_UNSUPPORTED`, `DELETE_DECLINED`,
    `DELETE_FAILED`, `DELETE_UNVERIFIED`, `SOURCE_GONE` (e
    `VALIDATION_FAILED` para a duplicata cuja cópia existente não passa na
    releitura).
-   Reconciliação a cada desbloqueio (M6/M7): operações antes do registro
    do item → FAILED/`INTERRUPTED`; READY_TO_DELETE_ORIGINAL (oferta
    descartada pelo bloqueio) → ORIGINAL_REMAINS; ORIGINAL_DELETE_REQUESTED
    → abre a `sourceUri`: `FileNotFoundException` → COMPLETED; ainda abre →
    ORIGINAL_REMAINS/`DELETE_FAILED`; outra falha → ORIGINAL_REMAINS/
    `DELETE_UNVERIFIED`.

### Regras de dados

-   Nunca usar nome original ou caminho original como nome físico do
    objeto criptografado.
-   Não guardar URI de origem indefinidamente.
-   Usar transações Room para consistência de metadados.
-   Definir política para registros órfãos e limpeza de operações
    incompletas.
-   Considerar criptografia de metadados do banco; Room por si só não
    criptografa o banco.

------------------------------------------------------------------------

## 7. Formato de armazenamento criptografado

Projetar e documentar um formato versionado para arquivos
criptografados. Não concatenar dados sem framing definido.

> **Implementado no M3 (ADRs 0002 e 0008).** Envelope
> `"MVLT" | formatVersion | keyId | ciphertext Tink AES-256-GCM-HKDF Streaming`,
> com segmentos de 64 KiB escolhidos por benchmark no aparelho. Cada
> segmento é autenticado e vinculado à posição; a associated data vincula
> versão, tipo e nome físico do objeto; seek por canal seekable. A chave do
> banco é independente e fica protegida junto com a DEK no slot de PIN. O
> slot exige o Keystore do aparelho a cada tentativa (`K_pin` HMAC) e usa
> PBKDF2-HMAC-SHA256 com 600 000 iterações.

O formato deve permitir: - Identificar versão do formato. - Identificar
algoritmo/parametrização. - Armazenar nonce/IV. - Armazenar dados
autenticados. - Detectar truncamento e corrupção. - Ler vídeos em fluxo
ou em blocos autenticados.

### Importante para vídeos

AES-GCM aplicado como uma única operação exige estratégia de leitura
compatível com o tamanho do arquivo e com o streaming. Não presumir que
`CipherInputStream` simples seja suficiente para seek aleatório e
reprodução eficiente.

Avaliar uma destas abordagens: 1. Arquivo dividido em blocos
independentes autenticados, cada bloco com nonce único e índice
associado como AAD; ou 2. Formato de streaming criptográfico maduro,
auditável e compatível com seek.

O player Media3 deve receber uma implementação de `DataSource` que leia
e descriptografe os blocos sob demanda. Seek deve mapear corretamente
offsets lógicos para blocos físicos e validar a autenticação de cada
bloco. Definir tamanhos de bloco e overhead por testes, não por
suposição.

A implementação criptográfica deve ser isolada em `core/crypto` e
coberta por testes de round-trip, corrupção, truncamento, reordenação de
blocos, nonce e seek.

------------------------------------------------------------------------

## 8. Fluxo transacional de importação

1.  Usuário seleciona uma mídia via seletor do Android.
2.  Criar `ImportOperation`.
3.  Abrir URI de origem e confirmar que é legível.
4.  Ler metadados mínimos necessários.
5.  Criar arquivo criptografado temporário no diretório privado.
6.  Ler origem em fluxo e criptografar para o destino.
7.  Gerar miniatura em fluxo/área temporária privada controlada e
    criptografá-la.
8.  Validar integridade do objeto criptografado lendo e autenticando o
    conteúdo.
9.  Renomear/mover atomicamente o temporário para o nome definitivo no
    diretório privado.
10. Persistir `MediaItem` e marcar pronto para exclusão do original em
    transação Room.
11. Solicitar exclusão do original usando API Android adequada e
    consentimento quando exigido.
12. Atualizar estado com o resultado.
13. Limpar temporários e URI de origem quando não forem mais
    necessários.

### Falhas e recuperação

-   Falha antes da validação: original permanece; remover temporários
    parciais.
-   Falha depois da validação e antes da exclusão: manter mídia no Vault
    e informar que original ainda existe.
-   Usuário cancela solicitação de exclusão: manter mídia no Vault e
    informar claramente.
-   Processo encerrado durante importação: ao reiniciar, reconciliar
    operações incompletas; nunca apagar original automaticamente sem uma
    nova verificação de integridade e uma política explícita.
-   Não repetir exclusão sem verificar estado atual do original.
-   Evitar duplicação quando o usuário tentar importar novamente a mesma
    URI; oferecer comportamento previsível.

**A exclusão do original deve ser uma etapa separada e explícita após a
confirmação da cópia.** O aplicativo não deve prometer que toda origem
será apagável: documentos de provedores, arquivos em nuvem ou URIs SAF
podem ter semânticas diferentes.

------------------------------------------------------------------------

## 9. Navegação e telas

### 9.1 Bloqueio

-   Campo/teclado numérico de PIN.
-   Ação biométrica se habilitada.
-   Mensagens genéricas de erro.
-   Sem mostrar prévias de conteúdo privado.

### 9.2 Galeria principal

-   Barra superior com título e ações essenciais.
-   Grade de miniaturas mista.
-   Indicador visual discreto para vídeos e duração.
-   Acesso a pastas.
-   Ação de importar.
-   Paginação incremental.

### 9.3 Pastas

-   Lista ou grade de pastas.
-   Criar pasta.
-   Abrir pasta.
-   Renomear/excluir.
-   Menu de movimentação de itens.

### 9.4 Visualizador

-   Foto em tela cheia.
-   Zoom/pan.
-   Navegação anterior/próxima.
-   Ações de mover para pasta e excluir.
-   Evitar exibir nome original por padrão.

### 9.5 Player

-   Reprodução inline/tela cheia.
-   Controles padrão.
-   Ações de mover para pasta e excluir.
-   Encerrar reprodução e liberar fonte ao sair.

### 9.6 Importação

-   Seletor nativo Android.
-   Progresso por arquivo e progresso total.
-   Estados: copiando, criptografando, verificando, solicitando exclusão
    e concluído.
-   Resumo final com itens cujo original não foi excluído.

------------------------------------------------------------------------

## 10. Milestones de implementação

Cada milestone deve ser implementado em uma sessão ou conjunto pequeno
de sessões, com escopo fechado, critérios de aceite e commit próprio.
Não avançar para o próximo milestone enquanto os critérios do atual não
forem atendidos.

### M0 --- Preparação do projeto e decisões técnicas

**Objetivo:** criar a base e registrar decisões que impactam segurança e
compatibilidade.

Tarefas: - Criar projeto Android Kotlin + Compose. - Definir `minSdk`,
`targetSdk` e versões estáveis das dependências. - Configurar Git e
estrutura de pacotes. - Configurar lint, formatação e testes. -
Configurar manifesto sem permissão INTERNET. - Configurar exclusão de
backup e transferência. - Criar `README.md` com instruções de build. -
Registrar ADRs (Architecture Decision Records) para criptografia,
chaves, armazenamento e vídeo em streaming.

Critérios de aceite: - App vazio compila e inicia. - Nenhuma permissão
de rede no manifesto final. - Backup/transferência desabilitados
conforme APIs atuais. - Build e testes básicos executam. - Decisões
críticas documentadas.

### M1 --- Esqueleto de navegação e design system

**Objetivo:** criar estrutura visual sem dados reais.

Tarefas: - Definir tema escuro. - Criar navegação entre bloqueio,
galeria, pastas e configurações. - Criar componentes reutilizáveis. -
Criar estados vazios, carregando e erro. - Criar telas de placeholder.

Critérios de aceite: - Navegação funcional. - UI adapta-se a diferentes
tamanhos. - Sem acesso a mídia ainda. - Componentes e rotas
documentados.

### M2 --- Banco local e repositórios

**Objetivo:** persistir pastas, mídias e operações.

Tarefas: - Implementar Room. - Criar entidades, DAOs e migrações. -
Implementar repositórios e casos de uso. - Criar testes de CRUD e
integridade referencial. - Implementar nomes UUID e política de
metadados protegidos. - Não persistir URIs de origem além do período
necessário.

Critérios de aceite: - Criar/renomear/excluir pastas. -
Criar/listar/remover registros de mídia de teste. - Mover mídia entre
pastas sem duplicar registro. - Testes passam. - Banco não contém
nomes/caminhos originais em texto puro, conforme política definida.

### M3 --- Cofre criptográfico e gerenciamento de chaves

**Objetivo:** implementar criptografia antes de integrar a importação
real.

Tarefas: - Implementar geração e proteção de chaves via Keystore. -
Implementar envelope encryption ou estratégia equivalente documentada. -
Definir formato versionado. - Implementar criptografia/descriptografia
de arquivos em fluxo. - Implementar autenticação de integridade. -
Implementar versionamento e tratamento de erro. - Criar testes
extensivos.

Critérios de aceite: - Round-trip de arquivos pequenos e grandes. -
Chaves não aparecem em logs ou arquivos em texto puro. - Alteração de
ciphertext causa falha de autenticação. - Truncamento e corrupção são
detectados. - Nonces nunca são reutilizados pela implementação. - Nenhum
arquivo descriptografado permanente é criado.

> **Concluído (ADR 0008).** O slot de PIN completo (criar, abrir, trocar)
> entrou no M3, sem UI. UI de PIN, tentativas, biometria, `FLAG_SECURE` e
> abertura do banco em runtime ficam no M4.

### M4 --- PIN, biometria e bloqueio

**Objetivo:** controlar acesso ao cofre.

Tarefas: - Tela de criação e confirmação de PIN. - Armazenar verificador
de PIN de forma segura, com KDF adequada e salt; nunca armazenar PIN. -
Integrar AndroidX Biometric e Keystore. - Implementar bloqueio
automático e ciclo de vida. - Implementar limitação de
tentativas/atraso. - Aplicar `FLAG_SECURE`. - Testar cenários de
biometria removida/alterada e indisponível.

Critérios de aceite: - Primeiro acesso exige PIN. - App bloqueia
conforme política. - Biometria funciona quando habilitada. - PIN
incorreto não desbloqueia. - Não há segredo em logs. - Tela sensível não
aparece em screenshots/tarefas recentes em aparelhos de teste.

> **Concluído (ADR 0009).** Primeiro acesso com aviso de que não há
> recuperação, PIN e confirmação, criação com progresso e oferta de
> digital. Tela de bloqueio com PIN e digital (`K_bio` com
> `BIOMETRIC_STRONG` por uso, invalidado por novo cadastro). Atraso a partir
> do 5º erro (30 s dobrando até 1 h), com o contador gravado antes da
> PBKDF2. Bloqueio imediato em `onStop`, `FLAG_SECURE` e sem miniatura em
> recentes. Sessão com escopo de aplicação abre o banco após o desbloqueio.
> Estados irrecuperáveis levam a uma tela bloqueante. A troca de PIN e a
> configuração do bloqueio automático (RF-02, RF-11) ficam no M14; a
> política do M4 é fixa.

### M5 --- Armazenamento privado e gerenciador de arquivos criptografados

**Objetivo:** criar a camada de persistência física dos objetos.

Tarefas: - Implementar diretórios privados para objetos, miniaturas e
temporários. - Gerar nomes físicos aleatórios. - Implementar escrita
atômica: temporário → validação → nome definitivo. - Implementar leitura
autenticada. - Implementar limpeza de arquivos órfãos. - Implementar
política de espaço livre e erros de armazenamento cheio.

Critérios de aceite: - Nenhum objeto salvo em diretório público. - Nomes
físicos não revelam conteúdo. - Escrita interrompida não produz item
válido. - Limpeza de temporários funciona. - Leitura detecta corrupção.

> **Concluído (ADR 0010).** `VaultObjectStore` grava em `tmp/`, valida
> decifrando o temporário inteiro (SHA-256 e tamanho do texto claro) e move
> atomicamente para `objects/` ou `thumbs/`; devolve o SHA-256 para o M6.
> Espaço: ciphertext estimado + reserva de 64 MiB contra o
> `StorageManager`; ENOSPC vira `StorageFull`. A limpeza de órfãos roda uma
> vez por processo após o primeiro desbloqueio (não na inicialização, como
> dizia o ADR 0004): apaga temporários, nomes inválidos e objetos sem
> registro, e marca `ERROR` registros sem objeto. Com a tabela de mídias
> vazia, objetos sem registro são mantidos (banco recriado). Nenhuma tela
> nova; a importação real fica no M6.

### M6 --- Importação de uma mídia (vertical slice)

**Objetivo:** importar um único arquivo de ponta a ponta, inicialmente
sem exclusão automática.

Tarefas: - Integrar Photo Picker. - Implementar leitura da URI em
fluxo. - Criptografar e persistir no Vault. - Gerar miniatura
criptografada. - Verificar integridade. - Persistir metadados mínimos. -
Exibir resultado. - Ainda não excluir original neste milestone.

Critérios de aceite: - Importar uma imagem e um vídeo de teste. -
Arquivos criptografados podem ser lidos pelo app. - Nenhum arquivo
descriptografado fica em armazenamento público. - Falhas deixam o
original intacto. - Importação de arquivo grande não carrega todo o
conteúdo na RAM.

> **Concluído (ADR 0011).** FAB "Importar" → Photo Picker (uma mídia) →
> importador com escopo de aplicação: metadados sem nome nem caminho, MIME
> real pelos bytes iniciais, cifra e validação pelo `VaultObjectStore`,
> deduplicação por SHA-256, miniatura WebP de 512 px gerada da origem em
> memória e cifrada, e uma transação com o item e a operação; termina em
> ORIGINAL_REMAINS. Progresso (copiando, criptografando, verificando),
> cancelar e diálogo de resultado com prévia. Cada bloqueio cancela a
> importação; a operação é reconciliada no desbloqueio. Esquema v2
> (`contentSha256`). O pacote da UI é `feature/mediaimport` (`import` é
> palavra-chave do Kotlin). A galeria continua vazia até o M9; regenerar
> miniaturas é do M8. Risco aberto para o M7: `createDeleteRequest`
> provavelmente não aceita URIs do picker (não verificado).

### M7 --- Exclusão autorizada do original

**Objetivo:** implementar o comportamento de remoção da mídia de origem.

Tarefas: - Identificar quando a URI representa mídia MediaStore e quando
vem de SAF/provedor. - Integrar `MediaStore.createDeleteRequest()` para
itens compatíveis, conforme versão Android. - Tratar
consentimento/cancelamento. - Tratar arquivos sem suporte à exclusão
direta. - Verificar resultado e atualizar `ImportOperation`. - Mostrar
resumo claro de sucesso/falha.

Critérios de aceite: - Original só é solicitado para exclusão após
validação da cópia. - Cancelamento não causa perda. - Falha de exclusão
mantém cópia do Vault e informa que o original permanece. - Não alegar
exclusão de nuvem, lixeiras ou cópias externas. - Testes em versões
Android-alvo.

> **Concluído (ADR 0012); teste manual pelo Photo Picker aprovado.**
> Depois da transação, a exclusão é oferecida
> ("Excluir original" / "Manter original" no diálogo de resultado) só
> quando a origem vira um item do MediaStore: URI do MediaStore, URI do
> provedor local do Photo Picker do próprio usuário (id = `_ID`, verificado
> no aparelho) ou documento SAF de mídia/armazenamento via `getMediaUri`;
> as demais não são excluíveis. Duplicatas só recebem a oferta depois de
> reler e decifrar a cópia existente inteira. A origem é aberta antes de
> oferecer e depois de qualquer resposta do `createDeleteRequest`
> (permanente): `FileNotFoundException` → COMPLETED; senão
> ORIGINAL_REMAINS com o motivo. A oferta vale na geração da sessão; o
> bloqueio a descarta e o reconciliador confere ORIGINAL_DELETE_REQUESTED.
> O diálogo do sistema só pausa a activity (verificado), então o Vault não
> bloqueia durante a confirmação. Nenhuma permissão nova e nenhuma
> migração. Testado no Android 17 (aparelho de referência).

### M8 --- Miniaturas e carregamento de imagens

**Objetivo:** apresentar miniaturas com segurança e eficiência.

Tarefas: - Integrar Coil ou alternativa com loader customizado. -
Descriptografar miniaturas sob demanda. - Configurar cache de memória
limitado. - Desabilitar cache de disco desprotegido ou implementar cache
criptografado privado. - Liberar recursos quando itens saem da
viewport. - Implementar placeholder e recuperação de miniatura
corrompida.

Critérios de aceite: - Miniaturas aparecem sem arquivos públicos
descriptografados. - Rolagem não bloqueia a thread principal. - Cache
limitado. - Falha de miniatura não derruba a galeria.

> **Concluído (ADR 0013); teste manual da regeneração aprovado.** Coil 3.7.0
> (só `coil-core` e `coil-compose-core`) com um `ImageLoader` próprio, sem
> cache em disco, sem rede e sem `ServiceLoader`. Cache de memória de 15% da
> classe de memória, no máximo 48 MiB, limpo em cada bloqueio e em
> `onTrimMemory`; pedidos recusados com o Vault bloqueado. Fetcher próprio:
> decifra a miniatura num array de até 4 MiB, decodifica com `ImageDecoder`
> no tamanho pedido (até 512 px) e zera o array. Miniatura ausente,
> corrompida ou nula é regenerada sob demanda a partir do conteúdo cifrado
> (imagem por descritor proxy, vídeo por `MediaDataSource`), uma por vez,
> com troca condicional no banco. A peça de miniatura substitui a prévia do
> resultado da importação; a rolagem foi validada numa grade só de teste com
> 200 miniaturas cifradas (a grade da galeria é do M9). Sem migração e sem
> mudança no formato cifrado.

### M9 --- Galeria unificada e paginação

**Objetivo:** implementar a experiência principal de galeria.

Tarefas: - Integrar Room Paging 3. - Implementar
`PagingSource`/`RemoteMediator` somente se realmente necessário; para
banco local, preferir PagingSource. - Criar `LazyVerticalGrid`. -
Ordenar por data. - Misturar fotos e vídeos. - Carregar próxima página
próximo ao fim. - Implementar refresh/invalidação após importação,
movimentação e exclusão.

Critérios de aceite: - Carrega página inicial limitada (ex.: 40). -
Próxima página é buscada sob demanda. - Não materializa toda a
biblioteca. - Funciona com conjunto de teste grande. - Chaves estáveis e
sem itens duplicados durante atualização.

> **Concluído (ADR 0014); teste manual pelo Photo Picker aprovado.** Paging 3.5.3 (`paging-common` e
> `paging-compose`) com um `PagingSource` próprio por keyset sobre o
> repositório, sem `room3-paging` e sem offset: páginas de 40, prefetch de
> 40, sem placeholders, até 400 itens em memória. Invalidação pelo
> `InvalidationTracker` do Room em `media_items` (importação, movimentação,
> exclusão e reparo de miniatura). As consultas keyset passaram para row
> value `(sortDate, id) < (?, ?)`, que o SQLCipher do aparelho executa como
> faixa do índice (a forma com `OR` percorria o índice); sem migração. Um
> pager novo a cada bloqueio, desbloqueio e troca de ordem; bloqueado, a
> fonte devolve erro sem abrir nada. Grade adaptativa com cabeçalho por mês,
> selo de vídeo com duração, ícone de erro para itens `ERROR` e descrição
> acessível; ordem mais recente/mais antiga em memória (persistência no
> M14). Tocar numa miniatura não faz nada até o M10/M11. Medido no aparelho
> com 10 000 linhas: página de 40 entre 1,3 e 12 ms conforme o estado do
> aparelho, igual no topo e a 9 000 linhas; a conexão única basta.

### M10 --- Visualizador de imagens

**Objetivo:** visualizar fotos em tela cheia.

Tarefas: - Tela de imagem. - Zoom/pan. - Navegação anterior/próxima. -
Leitura/descriptografia sob demanda. - Tratar orientação e formatos
suportados. - Limpar recursos ao sair.

Critérios de aceite: - Fotos grandes abrem sem travar UI. - Zoom e
navegação funcionam. - Não há cópia descriptografada permanente. -
Recursos são liberados ao sair.

> **Concluído (ADR 0015, decisões A aprovadas em 2026-12-20).** Rota
> em memória a partir da foto e ordem capturada na galeria, sem barra/rail.
> `ImageDecoder` em IO sobre a fonte proxy extraída do M8, sem temporário
> decifrado nem array com o arquivo comprimido inteiro. Bitmap ARGB_8888
> de até `min(10% da classe de memória, 32 MiB)`, lado máximo 4096 px,
> sem ampliar a fonte; a alocação real é conferida. Fotos maiores são
> reduzidas, e o zoom não recupera todo o detalhe original. O orçamento
> exclui parte da memória transitória do decoder/GPU. Pinça 1×–5× e pan
> limitado; swipe no encaixe inicial e botões acessíveis anterior/próxima,
> pulando vídeos por consultas IMAGE/keyset limitadas no banco. EXIF pela
> plataforma, formatos disponíveis no Android, animações como imagem
> estática; rotação mantém a foto e restaura o encaixe. Carregamento,
> erro genérico e nova tentativa. Sem cache de fotos completas nem
> prefetch; decodificações serializadas, com liberação das referências
> anteriores, cancelamento e descarte por geração ao sair/bloquear.
> Estado privado fora de Bundle/estado salvável. Esquema v2 e formato
> cifrado v1 preservados. Player, pastas e exclusão permanecem nos M11–M13.

### M11 --- Player de vídeos com streaming criptográfico

**Objetivo:** reproduzir vídeos sem descriptografar o arquivo inteiro.

Tarefas: - Implementar formato criptográfico em blocos autenticados ou
solução madura equivalente com seek. - Implementar `DataSource`
customizado do Media3. - Mapear leitura e seek entre offsets lógicos e
físicos. - Validar autenticação dos blocos. - Integrar controles do
ExoPlayer. - Tratar codec/formato incompatível, interrupção e ciclo de
vida. - Testar arquivos longos e seeks repetidos.

Critérios de aceite: - Reprodução começa sem carregar o vídeo inteiro. -
Seek funciona corretamente. - Corrupção de bloco é detectada. - Nenhum
arquivo completo descriptografado é criado. - Memória permanece limitada
em testes com vídeos grandes.

> **Concluído (ADR 0016, decisões A aprovadas em 2026-12-22; ADR 0005
> aceito).** Media3 1.11.2 (`media3-exoplayer` e `media3-ui-compose`, sem
> `media3-ui` nem `media3-ui-compose-material3`) com controles próprios em
> Material 3: reproduzir/pausar, seek com posição/duração, silenciar e tela
> cheia (abre em tela cheia; controles somem 2 s após o último toque;
> toque no centro pausa e mostra controles e barras do sistema).
> `DataSource` próprio sobre o canal seekable do Tink: canal novo a
> cada abertura, posição e tamanho do texto claro, URI opaca, fábrica presa
> a um item e a uma geração, leitura conferindo o desbloqueio; sem cache do
> Media3 e sem arquivo decifrado. Buffer explícito de 32 MiB (5–30 s,
> 1 s para iniciar/retomar), medido até ~117 Mbps sem travadas. Erros de
> criptografia, objeto ausente e sessão fechada não são tentados de novo;
> mensagens genéricas separam formato não suportado (inclusive sem faixa de
> vídeo suportada) de vídeo ilegível. `ACCESS_NETWORK_STATE` e `WAKE_LOCK`
> do Media3 removidas do manifesto; `keepScreenOn` durante a reprodução.
> Foco de áudio, pausa ao desconectar o fone, sem `MediaSession`,
> notificação ou segundo plano; log do Media3 desligado. Rota `Player` em
> memória com um vídeo, aberta pela galeria; player no ViewModel,
> liberado ao sair, voltar e bloquear. Mover e excluir no player
> continuam nos M12/M13. Esquema v2 e formato cifrado v1 preservados.

### M12 --- Pastas e gerenciamento da biblioteca

**Objetivo:** finalizar organização da mídia.

Tarefas: - UI de pastas. - Criar, renomear e excluir. - Navegar para
dentro da pasta. - Mover um item e seleção múltipla. - Galeria "Todas as
mídias". - Definir comportamento de exclusão de pasta sem excluir
mídias. - Atualizar paginação e contagens.

Critérios de aceite: - Pastas são virtuais. - Mover não copia arquivo
físico. - Excluir pasta preserva mídias e as move para raiz/sem pasta. -
Contagens e listagens permanecem consistentes.

> **Concluído (ADR 0017, decisões D1–D5 na opção A aprovadas em
> 2026-12-22).** Aba Pastas com "Sem pasta" fixa e pastas por nome com
> contagem (Paging 3 por keyset em `nameKey`, `COUNT` correlacionado pelo
> índice `(folderId, sortDate, id)`, invalidação pelo tracker em `folders`
> e `media_items`); FAB "Nova pasta", renomear/excluir no menu. Rota
> `FolderContent` acima de Pastas reaproveita a grade (escopo próprio,
> ordem global, cabeçalho por mês, título com contagem, renomear/excluir na
> barra), chave fixa no Navigation 3 e token por abertura. Excluir pasta
> pede confirmação com a contagem e roda numa transação (`UPDATE … SET
> folderId = NULL`, depois `DELETE`); as mídias voltam para "Sem pasta".
> Seleção múltipla em memória (toque longo/toque/voltar) em "Todas as
> mídias", na pasta e em "Sem pasta"; folha de destino com `SecureOn`
> ("Sem pasta", pastas paginadas, "Nova pasta…"); mover numa transação em
> lotes de 500, resultado em snackbar. "Mover para pasta" no visualizador e
> no player; o visualizador navega só no escopo de onde foi aberto.
> Diálogo de nome com `SecureOn`, texto no ViewModel, correção automática
> desligada e `IME_FLAG_NO_PERSONALIZED_LEARNING` (o teclado pode ignorar).
> O bloqueio descarta seleção, folha, diálogos e a rota. Pastas são
> virtuais: nenhum objeto cifrado é copiado. Esquema v2 e formato cifrado
> v1 preservados; importar direto para a pasta e excluir mídias ficam fora
> (M13).

### M13 --- Exclusão de itens do Vault e manutenção

**Objetivo:** permitir gerenciar o espaço privado.

Tarefas: - Excluir uma mídia ou seleção múltipla. - Remover miniaturas e
metadados. - Limpar temporários e órfãos. - Implementar confirmação. -
Exibir erros de armazenamento.

Critérios de aceite: - Itens excluídos não aparecem mais. - Objetos
associados são removidos do armazenamento privado. - Limpeza não remove
arquivos referenciados. - UI reflete alterações imediatamente.

> **Concluído (ADR 0018, decisões D1–D5 na opção A aprovadas em
> 2026-12-22).** Exclusão permanente, sem lixeira: "Excluir" na barra de
> seleção de "Todas as mídias", da pasta e de "Sem pasta" (a seleção é
> limpa depois), no visualizador (próxima foto do escopo, senão a anterior,
> senão fecha) e no player (libera o player e volta); itens `ERROR` também.
> Confirmação com `SecureOn`, contagem ("Excluir esta mídia?" / "Excluir N
> mídias?"), aviso de que não dá para desfazer e de que o flash não garante
> apagamento físico. Uma transação apaga as linhas em lotes de 500 e devolve
> os nomes físicos; depois, conteúdo e miniatura são apagados em
> `NonCancellable`; falha ao apagar fica para a manutenção de órfãos, que é
> re-armada para o próximo desbloqueio. Nunca há linha sem objeto. Um crash
> entre o commit e o apagamento com a tabela vazia deixa o resíduo cifrado
> mantido pela D4 do ADR 0010 até existir um registro. `MediaDeleter` recusa
> enquanto o importador não está ocioso e bloqueia novas importações durante
> a exclusão. Resultado em snackbar ("N mídias excluídas.", "…; alguns
> arquivos serão removidos depois.", "Não foi possível excluir. Nada foi
> alterado."); miniaturas excluídas saem do cache de memória. O bloqueio
> descarta confirmação e seleção, mas não interrompe o apagamento de
> arquivos de linhas já confirmadas. Esquema v2 e formato cifrado v1
> preservados; informações de armazenamento ficam no M14.

### M14 --- Configurações, hardening e privacidade

**Objetivo:** revisar a postura de segurança do app.

Tarefas: - Configuração de bloqueio automático. - Gerenciamento de
PIN/biometria. - Verificar backup/transferência desativados. - Verificar
ausência de INTERNET e SDKs de rede/analytics. - Revisar logs,
clipboard, notificações, intents e tarefas recentes. - Revisar cache de
bibliotecas. - Revisar metadados do banco e arquivos temporários. -
Revisar regras de ProGuard/R8 e configuração de release. - Documentar
limites de segurança e perda de dados.

Critérios de aceite: - Checklist de privacidade aprovado. - Nenhuma
mídia ou chave em logs. - Nenhum backup automático. - Sem dependência
funcional de rede. - Superfícies de exposição revisadas.

> **Concluído (ADR 0019, decisões D1–D6 aprovadas em 2026-12-22).**
> Bloqueio automático configurável ("Imediatamente", padrão; 30 s; 1 min;
> 5 min): tela apagada sempre bloqueia, e o prazo é conferido em `onStart`,
> antes do primeiro frame, com `elapsedRealtime` e `BOOT_COUNT`. O receiver
> de tela apagada continua registrado depois de um retorno dentro do prazo,
> para o caso de um broadcast enfileirado com o processo congelado
> (Android 14+). O player pausa em segundo plano.
>
> Preferências (tempo de bloqueio e ordem da galeria) ficam em
> `app_settings` no banco cifrado: esquema v3, migração 2→3 testada.
>
> Troca de PIN em Configurações: PIN atual pelo limitador de tentativas →
> novo → confirmação → ~6 s. O slot biométrico é mantido, e um bloqueio no
> meio não interrompe a troca; a tela de bloqueio avisa qual PIN vale.
>
> Armazenamento (fotos, vídeos, espaço do Vault, espaço livre), Sobre
> (versão, perda permanente, limites) e tela "Licenças", com a tarefa
> Gradle que falha se o release embarcar componente fora da lista.
>
> Release: só `arm64-v8a`, R8 sem chamadas de `android.util.Log` (`dexdump`
> → 0), sem `dependenciesInfo`. Overlays de outros apps ficam ocultos
> (`HIDE_OVERLAY_WINDOWS`).
>
> Checklist com evidências em `docs/privacy-checklist.md`. `bmgr` recusa o
> backup; a D2D continua não verificada (exige um segundo aparelho).

### M15 --- Testes integrados, desempenho e release pessoal

**Objetivo:** validar o produto completo no aparelho real.

Tarefas: - Testar importação de lote. - Testar arquivos grandes e vídeos
longos. - Testar armazenamento cheio. - Testar encerramento forçado
durante importação. - Testar reinicialização do aparelho. - Testar
biometria/PIN. - Testar exclusão cancelada e negada. - Testar milhares
de itens e rolagem. - Testar corrupção de arquivo e banco. - Testar
upgrade/migração. - Gerar APK de release assinado e guardar a chave de
assinatura com segurança.

Critérios de aceite: - Fluxos principais passam em aparelho real. -
Nenhuma perda do original por falha de importação. - Galeria mantém
desempenho aceitável com biblioteca grande. - Vídeos reproduzem por
streaming. - APK de release instala e inicia. - Procedimento de
build/instalação documentado.

> **Implementado (M15, ADR 0020).** Importação em lote sequencial pelo
> Photo Picker (`PickMultipleVisualMedia`), uma `ImportOperation` por item
> na vez dele, resumo por posição e uma única `createDeleteRequest` para os
> originais do lote, com conferência individual. Banco ilegível com o PIN
> certo leva a uma tela bloqueante própria, sem apagar nada.
>
> `applicationId` `br.com.heavygo.maivault` (debug com sufixo `.debug`),
> versão 1.0.0 (`versionCode` 2), release assinado com chave PKCS#12 em
> `signing/` (pasta ignorada pelo git, com o script `release.sh`);
> procedimento em `docs/release.md`.
>
> Testes opt-in no aparelho: processo encerrado em três pontos da
> importação, armazenamento cheio real, arquivo acima de 2 GiB, vídeo
> longo, 5 000 itens com `gfxinfo` e upgrade com dados a partir do M13.
> Resultados no ADR 0020.

------------------------------------------------------------------------

## 11. Estratégia de testes obrigatória

### Criptografia

-   Arquivo vazio.
-   Arquivo pequeno.
-   Arquivo grande.
-   Bytes aleatórios.
-   Corrupção de ciphertext.
-   Truncamento.
-   Reordenação/remoção de blocos.
-   Nonce inválido/repetido em testes controlados.
-   Chave ausente/inválida.
-   Versões antigas do formato.

### Importação

-   URI válida.
-   URI expirada/sem permissão.
-   Provedor lento.
-   Leitura interrompida.
-   Espaço insuficiente.
-   Processo morto durante cópia.
-   Falha ao gerar miniatura.
-   Falha na validação.
-   Cancelamento da exclusão original.

### Galeria

-   Zero itens.
-   Um item.
-   Mistura de fotos e vídeos.
-   Milhares de itens.
-   Miniatura corrompida.
-   Pasta vazia.
-   Mover itens durante paginação.
-   Exclusão durante paginação.

### Player

-   Vídeo curto e longo.
-   Codec suportado e não suportado.
-   Seek repetido.
-   Pausar/retomar.
-   Sair durante reprodução.
-   Rotação de tela.
-   Bloco criptográfico corrompido.
-   Interrupção de leitura.

### Segurança

-   Screenshot e app switcher.
-   Backup Android.
-   Logs.
-   PIN incorreto.
-   Biometria cancelada/indisponível.
-   App em background.
-   Reinicialização do aparelho.
-   Ausência de permissão de internet.

------------------------------------------------------------------------

## 12. Regras de trabalho para o LLM

Estas regras devem ser seguidas em todas as sessões:

1.  Ler este documento e o `README.md` antes de alterar o projeto.
2.  Ler `CLAUDE.md`, se existir, e respeitar suas instruções.
3.  Trabalhar somente no milestone solicitado; não antecipar
    funcionalidades de milestones futuros.
4.  Antes de codificar, resumir o objetivo, arquivos que pretende
    criar/alterar e riscos técnicos.
5.  Se uma decisão de segurança ou arquitetura não estiver especificada,
    não inventar uma solução silenciosamente: apresentar opções e
    recomendar uma.
6.  Não implementar criptografia própria. Usar APIs/bibliotecas
    reconhecidas e documentar a construção criptográfica.
7.  Nunca apagar o original antes da cópia criptografada ser validada.
8.  Nunca criar arquivos descriptografados em armazenamento público.
9.  Nunca adicionar permissão INTERNET, analytics, anúncios, SDK de
    rastreamento ou backend.
10. Não adicionar permissões amplas de armazenamento sem justificar e
    aprovar.
11. Não colocar operações de I/O, criptografia ou consultas pesadas na
    thread principal.
12. Não carregar toda a biblioteca ou vídeos inteiros na memória.
13. Escrever testes junto com cada funcionalidade.
14. Executar build, lint e testes relevantes ao final de cada milestone.
15. Não mascarar testes falhos nem remover testes para fazer o build
    passar.
16. Manter migrações Room e compatibilidade do formato criptográfico.
17. Não alterar decisões já registradas em ADR sem explicar o motivo.
18. Atualizar `README.md` e este documento quando uma decisão mudar.
19. Ao concluir um milestone, produzir relatório com: implementado,
    arquivos alterados, testes executados/resultados, limitações
    conhecidas e próximo milestone recomendado.
20. Fazer commit separado por milestone, com mensagem Conventional
    Commits, sempre na branch main.

### Template de prompt para iniciar uma sessão

> Leia `SPEC.md`, `README.md` e `CLAUDE.md` (se existir). Estamos
> trabalhando no milestone **M\[número\] --- \[nome\]**. Não implemente
> milestones posteriores. Primeiro, resuma o escopo, as decisões
> técnicas necessárias, os arquivos que pretende criar/alterar e os
> riscos. Aguarde minha aprovação se houver decisão arquitetural ou de
> segurança em aberto. Depois implemente somente esse milestone,
> escreva/atualize os testes, execute build, lint e testes relevantes, e
> finalize com um relatório de implementação e limitações.

------------------------------------------------------------------------

## 13. Definição de pronto (DoD) por milestone

Um milestone só está concluído quando:

-   Todos os critérios de aceite foram verificados.
-   Código compila.
-   Testes relevantes passam.
-   Não há regressões conhecidas sem registro.
-   Não há segredo ou dado privado em logs.
-   Documentação foi atualizada.
-   Alterações estão isoladas em commit.
-   Limitações e riscos remanescentes estão registrados.

------------------------------------------------------------------------

## 14. Riscos técnicos que exigem atenção especial

1.  **Exclusão da origem:** Photo Picker, MediaStore e SAF têm
    capacidades e regras diferentes. Nem todo arquivo selecionado poderá
    ser apagado pelo app.
2.  **Vídeo criptografado:** reprodução com seek exige formato
    criptográfico em blocos ou uma solução de streaming adequada;
    descriptografar o arquivo inteiro para um temporário não atende ao
    objetivo.
3.  **Metadados:** criptografar somente os bytes da mídia é insuficiente
    se nomes, datas, MIME types, dimensões e relações de pastas ficarem
    expostos.
4.  **Cache:** bibliotecas de imagem e vídeo podem manter buffers ou
    caches. A configuração precisa ser auditada e testada.
5.  **Chaves e PIN:** a política de Keystore/biometria e recuperação
    deve ser decidida antes de armazenar arquivos reais.
6.  **Desinstalação:** dados no armazenamento interno privado são
    removidos com a desinstalação. Sem backup, a perda é definitiva.
7.  **Flash storage:** excluir um arquivo não garante sobrescrita física
    das células antigas.
8.  **Fontes em nuvem:** o seletor pode apresentar itens de provedores
    remotos; importar um item pode criar uma cópia local no Vault, mas
    não significa excluir a cópia na nuvem.

------------------------------------------------------------------------

## 15. Ordem recomendada de execução

A ordem M0 → M15 foi escolhida para reduzir risco: primeiro decisões e
estrutura, depois banco e criptografia, em seguida autenticação e
armazenamento, então importação e exclusão, e só depois a experiência de
galeria, vídeo e pastas.

**Não começar pela interface completa da galeria.** O maior risco do
projeto está no desenho correto de chaves, formato criptográfico,
importação transacional e streaming de vídeo. Esses fundamentos precisam
ser validados antes de investir em acabamento visual.

**Primeiro milestone a executar: M0 --- Preparação do projeto e decisões
técnicas.**
