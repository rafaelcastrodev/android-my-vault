# Release pessoal: build, assinatura, guarda da chave e instalação

Procedimento do M15 (ADR 0020, D3 e D4). O release é instalado só no
aparelho de referência, por `adb`, sem loja.

| Build | `applicationId` | Nome | Assinatura |
|---|---|---|---|
| debug | `br.com.heavygo.maivault.debug` | Vault (debug) | chave debug do Android SDK (`~/.android/debug.keystore`) |
| release | `br.com.heavygo.maivault` | Vault | chave pessoal PKCS#12, fora do repositório |

Os dois convivem no aparelho. A suíte instrumentada roda no debug e apaga o
Vault dele, nunca o do release. O pacote do código continua `dev.myvault`
(`namespace`); só o `applicationId` mudou.

## 1. Chave de assinatura (uma vez)

Gerada por você, com o `keytool` do JDK. A senha é digitada só no prompt do
`keytool` e nunca vai para a linha de comando, para o repositório ou para o
Claude:

```bash
mkdir -p ~/.myvault-keys && chmod 700 ~/.myvault-keys
keytool -genkeypair -v -storetype PKCS12 \
  -keystore ~/.myvault-keys/myvault-release.p12 -alias myvault \
  -keyalg RSA -keysize 4096 -sigalg SHA256withRSA -validity 10958 \
  -dname "CN=Vault pessoal"
chmod 600 ~/.myvault-keys/myvault-release.p12
```

- RSA 4096, validade de 30 anos (10 958 dias), uma senha só (PKCS#12 usa a
  mesma para o arquivo e a chave).
- `.gitignore` já ignora `*.keystore`, `*.jks` e `keystore.properties`; o
  arquivo fica fora da árvore do projeto de qualquer forma.

Caminho e alias em `~/.gradle/gradle.properties` (fora do repositório; sem
senha):

```properties
myvault.release.storeFile=/home/<usuário>/.myvault-keys/myvault-release.p12
myvault.release.keyAlias=myvault
```

### Guarda da chave

- Faça **duas cópias offline** do `.p12` (por exemplo, dois pendrives
  guardados em lugares diferentes) e guarde a senha separada da chave, num
  gerenciador de senhas.
- **Perder a chave ou a senha = perder as atualizações:** o Android só
  instala uma atualização assinada pela mesma chave. Sem ela, a única saída
  é desinstalar o Vault, o que apaga o conteúdo (não há backup, ADR 0004).
- Não copie a chave para o aparelho, para a nuvem ou para o repositório.

Impressão digital do certificado (para conferir APKs depois):

```bash
keytool -list -v -storetype PKCS12 -keystore ~/.myvault-keys/myvault-release.p12 -alias myvault \
  | grep -E 'SHA256:'
```

## 2. Build assinado

A senha vem só do ambiente, lida com `read -s` no terminal da build. Sem a
variável, `assembleRelease` gera `app-release-unsigned.apk` (por isso
`./gradlew check assembleRelease` continua rodando sem a senha).

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
read -rs -p "Senha da chave: " MYVAULT_KEYSTORE_PASSWORD; echo
export MYVAULT_KEYSTORE_PASSWORD
./gradlew clean assembleRelease
unset MYVAULT_KEYSTORE_PASSWORD
ls app/build/outputs/apk/release/app-release.apk
```

Configuração: v1 desligado, v2 e v3 ligados. Com `minSdk` 33 o APK sai só com
o esquema v3 (verificado no 1.0.0), suportado desde a API 28.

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

Esperado: `package: name='br.com.heavygo.maivault' versionCode='2'
versionName='1.0.0'`, `native-code: 'arm64-v8a'`, "Verified using v3 scheme:
true", `Signer #1 certificate DN: CN=Vault pessoal` e o SHA-256 do certificado
igual ao da chave pessoal:

```
b231fbafb9a9e6e5389a0a7e9c2f3be53b83fc699e60c4a0f5d06fdddbcf1d23
```

Esse é o SHA-256 do certificado da chave gerada em 2026-12-22 (público; serve
para conferir qualquer APK futuro).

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
