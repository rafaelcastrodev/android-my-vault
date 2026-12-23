# Vault Android — instruções do projeto

Galeria privada Android (fotos/vídeos) com criptografia em repouso, uso pessoal,
um aparelho, offline, sem nuvem/backup. Requisitos e limites:
`SPEC_Vault_Android.md`. Decisões de arquitetura e segurança: `docs/adr/`.
Versões concluídas: 1.0.0 (plano M0–M15) e 1.1.0 (exportação para a galeria,
Atividade 1 de `docs/plan-export-and-backup.md`). Plano vigente: backup e
restauração (Atividade 2), dividido em sessões em `docs/plan-backup.md`; o
andamento está na tabela do próprio arquivo.

## Antes de qualquer alteração

1. Ler `README.md`, `SPEC_Vault_Android.md` e os ADRs da área afetada (índice
   em `docs/adr/README.md`; a tabela "Estrutura" do README liga pacotes a
   ADRs).
2. Trabalhar somente no escopo pedido ou na etapa em andamento do plano
   vigente; não antecipar etapas futuras.
3. Antes de codificar: resumir objetivo, arquivos a criar/alterar e riscos.
4. Decisão de segurança ou arquitetura não especificada (ou que altere um ADR):
   apresentar opções com recomendação e **aguardar aprovação**. Esta regra
   prevalece sobre a regra de autonomia do workspace para esse tipo de decisão;
   o restante segue autônomo. Decisão aprovada vira ADR novo, com o motivo.

## Regras invioláveis

- Nunca apagar o original antes da cópia criptografada ser validada.
- Nunca gravar conteúdo descriptografado em armazenamento público, MediaStore,
  cache compartilhado ou externo; nenhum arquivo temporário descriptografado
  permanente. Única exceção (ADR 0021): a exportação pedida e confirmada pelo
  usuário grava os itens escolhidos direto no MediaStore. Nenhum outro destino,
  cópia intermediária ou temporário descriptografado é permitido.
- Nunca adicionar permissão `INTERNET`, analytics, anúncios, SDK de
  rastreamento ou backend. Verificar o manifesto mesclado
  (`app/build/intermediates/merged_manifests/`) após adicionar dependências.
- Sem permissões amplas de armazenamento (`READ/WRITE_EXTERNAL_STORAGE`,
  `MANAGE_EXTERNAL_STORAGE`, `READ_MEDIA_*`) sem justificativa aprovada.
- Não implementar criptografia própria: usar JCA/Android Keystore/Tink ou
  equivalente mantido, e documentar a construção em ADR.
- Nada de I/O, criptografia ou consulta pesada na main thread.
- Não carregar a biblioteca inteira nem vídeos inteiros em memória.
- Nenhum nome de arquivo, caminho, URI, metadado privado, conteúdo, chave ou
  PIN em logs, notificações, clipboard ou intents.
- Manter migrações Room e compatibilidade do formato criptográfico versionado.
- Escrever testes junto com cada funcionalidade; não mascarar nem remover
  testes para fazer o build passar.

## Stack

Kotlin, Jetpack Compose, Room + Paging 3, Media3/ExoPlayer, Coil (ou
equivalente sem cache de disco público), AndroidX Biometric, Android Keystore,
Photo Picker / SAF, MediaStore (`createDeleteRequest`). Módulo único `app`,
pacotes por responsabilidade (`core/*`, `data/*`, `domain/*`, `feature/*`,
seção 3.3 da spec). Usar versões estáveis atuais; consultar os metadados Maven
antes de fixar versões.

## Convenções

- Código, identificadores, comentários, logs, commits, nomes de arquivo,
  testes e configs: inglês.
- Strings de UI: português brasileiro, em `res/values/strings.xml`.
- Tema escuro por padrão.
- Commits: Conventional Commits, um commit por etapa concluída, na branch
  `main`.
- Ao concluir uma etapa: relatório com implementado, arquivos alterados,
  testes executados e resultados, limitações conhecidas, próxima etapa.
  Atualizar `README.md`/spec/ADRs quando uma decisão mudar.

## Ambiente

- JDK 21 (`/usr/lib/jvm/java-21-openjdk-amd64`; `JAVA_HOME` não definido no
  shell — exportar se o Gradle reclamar). Android Studio em `/opt/android-studio`.
- Android SDK em `$ANDROID_HOME` (`~/Android/Sdk`): platforms 33/35/36/37.0/37.2 (`compileSdk` 37.2),
  build-tools até 36.1.0, platform-tools 37.0.0.
- Sem `gradle` no PATH: usar sempre `./gradlew` (Gradle 9.9.4, AGP 9.5.3, KGP 2.5.0; ADR 0001).
- Verificação padrão antes de concluir: `./gradlew spotlessCheck check assembleRelease` e, quando houver código Android afetado, `./gradlew connectedDebugAndroidTest`.
- **adb**: o PATH resolve `/usr/bin/adb` (34.0.4, Debian) antes do SDK. Usar
  `$ANDROID_HOME/platform-tools/adb` para evitar conflito de versão do servidor.

## Aparelho de teste (único alvo de testes instrumentados)

- Motorola moto g86 5G, serial `ZF525JVG7R`, Android 17 (API 37), arm64-v8a.
- Biometria: impressão digital `BIOMETRIC_STRONG` (utilizável com
  `CryptoObject`/chaves do Keystore); face Motorola `BIOMETRIC_CONVENIENCE`
  (não serve para chaves vinculadas a autenticação; não depender dela).
- Keystore em hardware (TEE); **sem StrongBox** — não exigir
  `setIsStrongBoxBacked(true)`.
- Há um segundo usuário/perfil (user 11) no aparelho; `adb shell` não tem
  acesso a ele. Instalar e testar no usuário 0.
- Comandos usuais:
  - `./gradlew assembleDebug testDebugUnitTest lintDebug`
  - `./gradlew installDebug`
  - `./gradlew connectedDebugAndroidTest`
  - `$ANDROID_HOME/platform-tools/adb -s ZF525JVG7R logcat --pid=$(adb shell pidof <applicationId>)`
- Testes que exigem interação física (biometria, diálogo de exclusão do
  MediaStore, Photo Picker): preparar o cenário e pedir ao usuário que execute
  a etapa manual no aparelho.
