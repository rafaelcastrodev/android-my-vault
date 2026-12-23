# Release pessoal: build, assinatura, guarda da chave e instalação

Procedimento do M15 (ADR 0020, D3 e D4). O release é instalado só no
aparelho de referência, por `adb`, sem loja.

| Build | `applicationId` | Nome | Assinatura |
|---|---|---|---|
| debug | `br.com.heavygo.maivault.debug` | Vault (debug) | chave debug do Android SDK (`~/.android/debug.keystore`) |
| release | `br.com.heavygo.maivault` | Vault | chave pessoal PKCS#12 em `signing/` (ignorada pelo git, nunca versionada) |

Os dois convivem no aparelho. A suíte instrumentada roda no debug e apaga o
Vault dele, nunca o do release. O pacote do código continua `dev.myvault`
(`namespace`); só o `applicationId` mudou.

## 1. Chave de assinatura (uma vez)

A chave fica em `signing/` na raiz do projeto. A pasta é ignorada pelo git
(`/signing/` no `.gitignore`) e nunca é versionada; o script de release, na
mesma pasta, também não. A chave foi movida para lá em 2026-12-22, a pedido do
usuário (antes ficava em `~/.myvault-keys/`; ADR 0020, D4).

Gerada por você, com o `keytool` do JDK. A senha é digitada só no prompt do
`keytool` e nunca vai para a linha de comando, para o repositório ou para o
Claude:

```bash
mkdir -p signing && chmod 700 signing
keytool -genkeypair -v -storetype PKCS12 \
  -keystore signing/myvault-release.p12 -alias myvault \
  -keyalg RSA -keysize 4096 -sigalg SHA256withRSA -validity 10958 \
  -dname "CN=Vault pessoal"
chmod 600 signing/myvault-release.p12
```

- RSA 4096, validade de 30 anos (10 958 dias), uma senha só (PKCS#12 usa a
  mesma para o arquivo e a chave).
- Nada em `~/.gradle/gradle.properties`: o script passa o caminho e o alias
  com `-P`.

### Guarda da chave

- Faça **duas cópias offline** do `.p12` (por exemplo, dois pendrives
  guardados em lugares diferentes) e guarde a senha separada da chave, num
  gerenciador de senhas.
- **Perder a chave ou a senha = perder as atualizações:** o Android só
  instala uma atualização assinada pela mesma chave. Sem ela, a única saída
  é desinstalar o Vault, o que apaga o conteúdo (não há backup, ADR 0004).
- Dentro do projeto, a chave segue qualquer cópia, backup ou sincronização
  da pasta `my-vault`. Não copie a pasta para a nuvem nem para o aparelho, e
  nunca use `git add -f` em `signing/`.
- O `signing/release.sh` também não é versionado. Guarde uma cópia junto com
  as cópias da chave, ou recrie-o a partir da seção 2.

Impressão digital do certificado (para conferir APKs depois):

```bash
keytool -list -v -storetype PKCS12 -keystore signing/myvault-release.p12 -alias myvault \
  | grep -E 'SHA256:'
```

## 2. Build assinado

```bash
bash signing/release.sh            # build + verificações; APK em signing/out/
bash signing/release.sh --install  # idem, depois adb install -r e início no aparelho
```

O script:

1. Recusa rodar se a chave não estiver em `signing/`, se a pasta não for
   ignorada pelo git, se algum arquivo dela for rastreado ou se a chave não
   tiver permissão 600.
2. Lê a senha com `read -s`, exporta `MYVAULT_KEYSTORE_PASSWORD` só para a
   build e apaga a variável no fim.
3. Roda `./gradlew --no-configuration-cache clean assembleRelease`, com
   caminho e alias por `-P`. Sem o cache de configuração, a senha lida do
   ambiente não fica gravada em `.gradle/configuration-cache/`.
4. Faz as verificações da seção 3. Confere o SHA-256 do certificado contra
   o valor esperado e exige zero referências a `android.util.Log`.
5. Copia o APK para `signing/out/vault-<versionName>-<versionCode>.apk` e
   imprime o SHA-256.

Sem a senha, `./gradlew check assembleRelease` gera
`app-release-unsigned.apk`, como antes.

Configuração: v1 desligado, v2 e v3 ligados. Com `minSdk` 33 o APK saiu só com
o esquema v3 (verificado no 1.0.0), suportado desde a API 28. Com `minSdk` 30
(ADR 0023) continua só com o v3 (verificado no 1.1.1).

## 3. Verificações antes de instalar

```bash
BT=$ANDROID_HOME/build-tools/36.1.0
APK=app/build/outputs/apk/release/app-release.apk
$BT/apksigner verify --verbose --print-certs $APK      # v3 verdadeiro; SHA-256 do certificado = o da seção 1
$BT/aapt2 dump badging $APK | grep -E "^package|application-label:|native-code"
$BT/aapt2 dump permissions $APK                        # só a allowlist do ADR 0019
unzip -o -q $APK 'classes*.dex' -d /tmp/vault-dex
for f in /tmp/vault-dex/classes*.dex; do $BT/dexdump -d $f | grep -c 'Landroid/util/Log;'; done   # 0 em cada
```

Esperado: `package: name='br.com.heavygo.maivault' versionCode='4'
versionName='1.1.1'`, `native-code: 'arm64-v8a'`, "Verified using v3 scheme:
true", `Signer #1 certificate DN: CN=Vault pessoal` e o SHA-256 do certificado
igual ao da chave pessoal:

```
b231fbafb9a9e6e5389a0a7e9c2f3be53b83fc699e60c4a0f5d06fdddbcf1d23
```

Esse é o SHA-256 do certificado da chave gerada em 2026-12-22 (público; serve
para conferir qualquer APK futuro; o `signing/release.sh` o compara
automaticamente).

## 4. Instalação

```bash
ADB=$ANDROID_HOME/platform-tools/adb
$ADB -s ZF525JVG7R install app/build/outputs/apk/release/app-release.apk     # primeira vez
$ADB -s ZF525JVG7R install -r app/build/outputs/apk/release/app-release.apk  # atualizações (mantém os dados)
$ADB -s ZF525JVG7R shell pm path br.com.heavygo.maivault
$ADB -s ZF525JVG7R shell am start -n br.com.heavygo.maivault/dev.myvault.MainActivity
```

- Atualizações só por `install -r` com o mesmo certificado e `versionCode`
  maior. Nunca use `adb uninstall` no release: apaga o Vault.
- O `adb` do SDK, não o `/usr/bin/adb` do sistema (versões misturadas
  derrubam o servidor).

## 5. Antes de publicar uma versão nova

1. `./gradlew spotlessCheck check assembleRelease` e
   `./gradlew connectedDebugAndroidTest` verdes.
2. Aumentar `versionCode` (e `versionName`) em `app/build.gradle.kts`.
3. Mudança de esquema: migração Room testada (`VaultMigrations`,
   `VaultDatabaseMigrationTest`).
4. Build assinado, verificações da seção 3 e `install -r`.
