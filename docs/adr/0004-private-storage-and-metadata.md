# ADR 0004 — Armazenamento privado e proteção de metadados

**Status:** Aceita (2026-12-17) — SQLCipher e layout de diretórios;
armazenamento físico implementado no M5 (ADR 0010)

## Contexto

Spec 2.1, 6 e risco 3: objetos só no armazenamento interno privado; nomes
físicos sem relação com o original; Room não criptografa o banco; datas, MIME,
dimensões e pastas também são sensíveis. A galeria ordena por data com
Paging 3, sem materializar a biblioteca (RF-08).

## Armazenamento físico

Implementado no M5; escrita, espaço livre e manutenção em detalhe no ADR 0010.

- Raiz: `Context.noBackupFilesDir/vault/` (armazenamento credential-encrypted
  padrão). A documentação de Auto Backup declara esse diretório sempre
  excluído, mesmo se incluído por regra; reforça o ADR 0001.
- Subdiretórios: `objects/`, `thumbs/`, `tmp/`, `keys/` (slots do ADR 0003;
  `keys/pin.slot` implementado no M3, ADR 0008).
- Nome físico: 128 bits aleatórios em hex, sem extensão.
- Diretórios planos (sem subdiretórios por prefixo).
- Escrita: `tmp/` → `fsync` → validação autenticada (decifragem completa
  comparando SHA-256 e tamanho do texto claro) → `Files.move(ATOMIC_MOVE)`
  para o destino (mesmo sistema de arquivos) → `fsync` do diretório. Antes,
  checagem de espaço livre com reserva de 64 MiB (ADR 0010, D1 e D2).
- Limpeza de `tmp/` e reconciliação de órfãos (arquivo sem registro; registro
  sem arquivo → `ERROR`). **Alterado no M5 (ADR 0010, D3):** roda uma vez por
  processo após o primeiro desbloqueio, e não na inicialização, porque a
  consulta de referências exige o banco, que só abre desbloqueado. "Sem
  `ImportOperation` ativa" virou o registro de escritas ativas em memória: um
  nome fica protegido até a transação que o grava terminar.
- Exclusão por `File.delete`, sem sobrescrita (spec 2.2, risco 7).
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
