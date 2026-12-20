# Gerar o instalador do REVOLKOV VAULT

Passo a passo para gerar `dist\REVOLKOV VAULT-<versão>.exe` de forma repetível, publicar e atualizar uma instalação existente sem perder o cofre.

## Pré-requisitos (versões fixas)

| Ferramenta | Versão | Onde o script procura |
|---|---|---|
| JDK | 21 (anote o `java -version` usado em cada release) | `C:\Program Files\Java\jdk-21` |
| WiX Toolset | 3.14 | `C:\Program Files (x86)\WiX Toolset v3.14\bin` |
| Maven | 3.9+ | no `PATH` |

As bibliotecas têm versão fixa no `pom.xml` (JavaFX 21.0.2, Bouncy Castle 1.85.2). Nada é baixado "na versão mais nova".

## 1. Versão

A versão do produto existe em **um lugar só**: `<version>` no `pom.xml`.

- Formato `x.y.z`, só números (o Windows/MSI não aceita `-SNAPSHOT`). O teste `AppVersionTest` falha se o formato estiver errado.
- **Cada instalador novo precisa de um número maior que o anterior.** Com o mesmo número, ou um menor, o Windows não atualiza o app e não avisa.
- O app mostra essa versão em **Ajuda**, e o instalador usa a mesma (o script confere que o app compilado e o instalador têm a mesma versão).

## 2. Compilar e testar

```bash
mvn clean package
```

Isso roda todos os testes, gera `target/classes/app-version.properties` com a versão do `pom.xml` e copia para `target/deps/` os `.jar` de que o app precisa (JavaFX e Bouncy Castle).

> Se o `clean` falhar com "Failed to delete … target\test-tmp\…", essa pasta foi criada por outra conta do Windows. Apague a pasta `target` como administrador e rode de novo.

## 3. Gerar o instalador

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\package-installer.ps1
```

O script:
1. lê a versão do `pom.xml` e para se o app compilado for de outra versão;
2. para se faltar o JavaFX ou o Bouncy Castle em `target/deps`;
3. limpa a pasta de entrada (`target/jpackage-input`), para não levar `.jar` velho;
4. monta o `.jar` do app e chama o `jpackage` com a arte do assistente (`packaging-resources/`) e o **UpgradeCode fixo** `F09C216E-2F35-4A80-A093-56815FB1D3E7`.

Resultado: `dist\REVOLKOV VAULT-<versão>.exe`.

### Sobre "reproduzível"

As entradas são fixas (versões das ferramentas e bibliotecas, versão do produto, UpgradeCode, pasta de entrada limpa), então o mesmo commit gera o mesmo app. O `.exe` **não** sai idêntico byte a byte de um build para outro: o `jpackage`/WiX gravam datas dentro do instalador. Para identificar um release:

```powershell
Get-FileHash ".\dist\REVOLKOV VAULT-1.9.2.exe" -Algorithm SHA256
git tag v1.9.2
```

Publique o SHA-256 junto com o instalador na página de Releases.

## 4. Testar o app empacotado ANTES de publicar

Gere uma cópia avulsa (sem instalar) que use uma pasta de cofre temporária. O desvio da pasta precisa ir **dentro** do pacote (`--java-options`); a variável `JDK_JAVA_OPTIONS` **não** chega ao app empacotado, e ele abriria o cofre real.

```powershell
$tmp = Join-Path $env:TEMP "rv-smoke"; New-Item -ItemType Directory -Force $tmp | Out-Null
New-Item -ItemType Directory -Force target\smoke-in | Out-Null
Copy-Item target\deps\*.jar target\smoke-in\
& "C:\Program Files\Java\jdk-21\bin\jar.exe" --create --file target\smoke-in\revolkov-vault.jar --main-class com.revolkov.vault.Launcher -C target\classes .
& "C:\Program Files\Java\jdk-21\bin\jpackage.exe" --type app-image --name RVTEST --input target\smoke-in --main-jar revolkov-vault.jar --main-class com.revolkov.vault.Launcher --java-options "-Dvault.dir=$tmp" --dest target\smoke
& ".\target\smoke\RVTEST\RVTEST.exe"
```

Confira: o app abre, pede para criar um cofre (a pasta temporária está vazia), e `"$tmp\logs\diagnostico.0.log"` não tem erro.

## 5. Atualizar uma instalação existente

- O cofre fica em `%USERPROFILE%\password-manager\`, **fora** da pasta de instalação. Instalar, atualizar ou desinstalar o app não mexe nele.
- Com o mesmo UpgradeCode e uma versão maior, o instalador novo substitui o anterior no mesmo lugar.
- Escolha uma pasta própria no assistente (ex.: `C:\Program Files\REVOLKOV VAULT`). Escolher a raiz de um disco (`E:\`) espalha `app\` e `runtime\` na raiz.
- **Voltar para uma versão anterior não é seguro**: a partir da 1.8 o conteúdo do cofre é gravado no formato v3, que versões anteriores não leem.

### Roteiro do teste de atualização (fazer a cada release)

1. Faça um backup do cofre pelo app (Backups → Criar backup) e anote quantas credenciais existem.
2. Feche o app.
3. Rode o instalador novo sobre a instalação atual, sem desinstalar antes.
4. Confira em "Aplicativos instalados" do Windows que aparece só uma entrada, com a versão nova.
5. Abra o app: a Ajuda mostra a versão nova; o cofre abre com a mesma senha e com as mesmas credenciais.
6. Edite uma credencial, feche e abra de novo: a alteração continua lá.

## 6. Build de avaliação (teste com prazo)

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\package-trial.ps1 -WindowHours 48 -BackstopDays 7
```

Gera `REVOLKOV VAULT (teste 48h)-<versão>.exe`, com UpgradeCode próprio (instala ao lado da versão normal, sem conflito). Não é proteção contra cópia: serve para um teste com prazo combinado. Ver `TrialGate`.

## Problemas conhecidos

| Sintoma | Causa e solução |
|---|---|
| `light.exe` sai com código 216 | Pasta de trabalho do `jpackage` suja. O script já usa `target\jpackage-temp` limpa a cada execução. |
| App instalado não abre ("JavaFX runtime components are missing") | Faltou o JavaFX no pacote. Rode `mvn clean package` (gera `target/deps`) antes do script. |
| Instalador rodou, mas a versão instalada não mudou | O número da versão não aumentou. Suba o `<version>` do `pom.xml`. |
| SmartScreen: "aplicativo não reconhecido" | O instalador não tem assinatura digital. Ver `docs/AVALIACAO-FUTURA.md`. |

## Linux

```bash
sudo apt install openjdk-21-jdk maven fakeroot
./package-linux.sh         # .jar e .deb em dist/
./package-linux.sh --jar   # só o .jar
```

O script compila, roda os testes e usa a versão do `pom.xml`. O `.deb` instala em `/opt/revolkov-vault`; desinstalar (`sudo apt remove revolkov-vault`) não toca em `~/password-manager`. As dependências do pacote são as do sistema em que ele foi gerado: gere no Ubuntu 24.04 para instalar no 24.04.

Para testar sem tocar no cofre real: `java -Dvault.dir=/tmp/cofre-teste -jar dist/revolkov-vault-<versão>-linux.jar`.
