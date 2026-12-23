# Especificação do Projeto --- Vault Android

**Versão:** 1.1\
**Data:** 17/12/2026 (revisada em 23/12/2026)\
**Status:** requisitos e limites vigentes; versão 1.1.0 implementada\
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

Única exceção (ADR 0021): a exportação pedida e confirmada pelo usuário
(RF-12) grava os itens escolhidos direto no MediaStore, sem cópia
intermediária nem outro destino. A cópia publicada fica fora da proteção
do Vault.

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
-   Não expor arquivos por `FileProvider` ou URI compartilhável. A
    exportação explícita (RF-12, ADR 0021) usa só o MediaStore e não
    entrega URI a outros apps.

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

### RF-12 --- Exportação para a galeria

Decisões no ADR 0021.

-   Exportar uma ou várias mídias para a galeria do aparelho, a partir da
    seleção, do visualizador ou do player.
-   Pedir confirmação com a contagem, a escolha entre manter (padrão) ou
    remover do Vault, o aviso de que outros apps verão a mídia e apps de
    nuvem podem enviá-la, e o aviso sobre a data.
-   Gravar em `Pictures/Exportados` e `Movies/Exportados`, sem alterar os
    bytes e sem permissão nova.
-   Manter o item pendente até tamanho e SHA-256 conferirem; só então
    publicar. Falha ou cancelamento apaga o item pendente.
-   Remover do Vault só no fim do lote e só os itens cuja cópia publicada
    passa numa nova conferência. Lote interrompido não remove nada.
-   Cancelar a exportação quando o Vault bloquear.
-   Mostrar progresso, permitir cancelar e apresentar o resultado do lote
    com os motivos de falha.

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
-   Ações de mover para pasta, exportar e excluir.
-   Evitar exibir nome original por padrão.

### 9.5 Player

-   Reprodução inline/tela cheia.
-   Controles padrão.
-   Ações de mover para pasta, exportar e excluir.
-   Encerrar reprodução e liberar fonte ao sair.

### 9.6 Importação

-   Seletor nativo Android.
-   Progresso por arquivo e progresso total.
-   Estados: copiando, criptografando, verificando, solicitando exclusão
    e concluído.
-   Resumo final com itens cujo original não foi excluído.

------------------------------------------------------------------------

## 10. Milestones de implementação

Plano M0–M15 concluído na versão 1.0.0 e removido deste documento. O texto
original está no histórico do git (`git show 2c3b149:SPEC_Vault_Android.md`).
As decisões estão nos ADRs (`docs/adr/`).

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

## 12. Regras de trabalho

Mantidas em `CLAUDE.md`. O código e os ADRs citam duas pelo número antigo:

-   **Regra 16:** manter migrações Room e compatibilidade do formato
    criptográfico.
-   **Regra 17:** não alterar decisões já registradas em ADR sem explicar o
    motivo.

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
