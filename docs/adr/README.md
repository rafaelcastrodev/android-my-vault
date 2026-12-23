# Architecture Decision Records

Formato: contexto, opções, decisão, consequências. Status possíveis:
**Proposta** (aguarda aprovação), **Aceita**, **Substituída por NNNN**.
Decisões aceitas só mudam com um novo ADR que explique o motivo (regra 17 da spec).

Os ADRs são o registro da época em que foram escritos. Referências a
milestones (M0–M15), à seção 10 da spec, a `docs/navigation.md` e a
`docs/privacy-checklist.md` apontam para o plano da versão 1.0.0, disponível
no histórico do git (commit `2c3b149`).

| ADR | Título | Status | Bloqueia |
|---|---|---|---|
| [0001](0001-platform-and-build.md) | Plataforma, SDKs e build | Aceita | `minSdk` substituído pelo ADR 0023 |
| [0002](0002-content-encryption-format.md) | Criptografia e formato dos objetos | Aceita | — |
| [0003](0003-key-management-pin-biometrics.md) | Hierarquia de chaves, PIN e biometria | Aceita | — |
| [0004](0004-private-storage-and-metadata.md) | Armazenamento privado e proteção de metadados | Aceita | — |
| [0005](0005-encrypted-video-streaming.md) | Reprodução de vídeo criptografado com seek | Aceita | — |
| [0006](0006-navigation-and-lock-gate.md) | Navegação e portão de bloqueio | Aceita | — |
| [0007](0007-local-database-and-data-model.md) | Banco local: Room 3 + SQLCipher e modelo de dados | Aceita | — |
| [0008](0008-crypto-vault-and-key-hierarchy.md) | Cofre criptográfico: formato, hierarquia de chaves e slot de PIN | Aceita | — |
| [0009](0009-pin-biometrics-and-lock.md) | PIN, biometria e bloqueio | Aceita | D2 substituída pelo ADR 0019 |
| [0010](0010-private-object-storage.md) | Armazenamento privado e gerenciador de objetos cifrados | Aceita | — |
| [0011](0011-single-media-import.md) | Importação de uma mídia (vertical slice) | Aceita | — |
| [0012](0012-authorized-original-deletion.md) | Exclusão autorizada do original | Aceita | — |
| [0013](0013-thumbnails-and-image-loading.md) | Miniaturas e carregamento de imagens | Aceita | — |
| [0014](0014-unified-gallery-and-paging.md) | Galeria unificada e paginação | Aceita | — |
| [0015](0015-image-viewer.md) | Visualizador de imagens | Aceita | — |
| [0016](0016-video-player.md) | Player de vídeo com streaming criptográfico | Aceita | — |
| [0017](0017-folders-and-library-management.md) | Pastas e gerenciamento da biblioteca | Aceita | — |
| [0018](0018-vault-item-deletion.md) | Exclusão de itens do Vault e manutenção | Aceita | — |
| [0019](0019-settings-hardening-and-privacy.md) | Configurações, hardening e privacidade | Aceita | Substitui a D2 do ADR 0009; D6 limitada ao Android 12+ pelo ADR 0023 |
| [0020](0020-integration-performance-and-release.md) | Lote, robustez, desempenho e release pessoal | Aceita | — |
| [0021](0021-export-to-gallery.md) | Exportar para a galeria | Aceita | Exceção à regra de armazenamento (spec 2.1) |
| [0023](0023-minimum-android-version.md) | Versão mínima do Android | Aceita | Substitui o `minSdk` do ADR 0001 |
