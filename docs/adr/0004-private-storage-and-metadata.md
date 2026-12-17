# ADR 0004 — Armazenamento privado e proteção de metadados

**Status:** Aceita (2026-12-17) — SQLCipher e layout de diretórios

## Contexto

Spec 2.1, 6 e risco 3: objetos só no armazenamento interno privado; nomes
físicos sem relação com o original; Room não criptografa o banco; datas, MIME,
dimensões e pastas também são sensíveis. A galeria ordena por data com
Paging 3, sem materializar a biblioteca (RF-08).

## Armazenamento físico (proposta)

- Raiz: `Context.noBackupFilesDir/vault/` (armazenamento credential-encrypted
  padrão). A documentação de Auto Backup declara esse diretório sempre
  excluído, mesmo se incluído por regra; reforça o ADR 0001.
- Subdiretórios: `objects/`, `thumbs/`, `tmp/`, `keys/` (slots do ADR 0003;
  `keys/pin.slot` implementado no M3, ADR 0008).
- Nome físico: 128 bits aleatórios em hex, sem extensão.
- Escrita: `tmp/` → `fsync` → validação autenticada → `Files.move(ATOMIC_MOVE)`
  para o destino (mesmo sistema de arquivos).
- Na inicialização: apagar `tmp/` e reconciliar órfãos (arquivo sem registro
  e sem `ImportOperation` ativa; registro sem arquivo → estado de erro).
- `android:hasFragileUserData` mantido no padrão (`false`): as chaves do
  Keystore são apagadas na desinstalação, então manter os dados não os
  tornaria recuperáveis.

## Metadados — opções

**A. SQLCipher for Android + Room (recomendada)**
Banco inteiro cifrado (páginas, WAL e journal). `ORDER BY originalDate` e
Paging funcionam normalmente. Chave do banco protegida junto com a DEK
(ADR 0008, D2: 256 bits aleatórios independentes, no mesmo payload do slot).
O texto original dizia "derivada da DEK". O banco só abre após o desbloqueio. Custo: biblioteca nativa no APK.
Verificações do M2 concluídas (ADR 0007): compatível com Room 3.0.3 via
`SQLCipherDriver`; AAR sem permissões (manifesto mesclado verificado no
build); licença "BSD-style" com exigência de atribuição.

**B. Criptografia por campo com Tink AEAD nas colunas**
Sem lib nativa. Porém ordenar/paginar por data cifrada é impossível: exige
deixar a data em claro (vazamento) ou ordenar em memória (viola RF-08).

**C. Sem criptografia de metadados (só FBE + sandbox)**
Mais simples; não trata o risco 3 da spec.

## Decisão

- Opção A; arquivo do banco também em `noBackupFilesDir/vault/`. Implementação,
  chave bruta e modelo de dados: ADR 0007.
- `ImportOperation.sourceUri` apagada ao concluir/falhar a operação.
- Preferências não secretas (tempo de bloqueio automático) em DataStore no
  armazenamento privado; nada sensível nelas.
