param(
    [string]$Version = "1.5.1"
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$jdkBin = "C:\Program Files\Java\jdk-21\bin"
$wixBin = "C:\Program Files (x86)\WiX Toolset v3.14\bin"
$classes = Join-Path $projectRoot "target\classes"
$inputDir = Join-Path $projectRoot "target\jpackage-input"
$temp = Join-Path $projectRoot "target\jpackage-temp"
$dist = Join-Path $projectRoot "dist"
$resources = Join-Path $projectRoot "packaging-resources"
$dialogBmp = Join-Path $resources "installer-dialog.bmp"
# O Argon2id vem do Bouncy Castle (ver VaultCrypto). Sem este jar dentro do
# instalador, o app instala normalmente e quebra ao abrir o cofre, com
# NoClassDefFoundError - por isso a verificação é obrigatória aqui.
$bcJar = Get-ChildItem (Join-Path $projectRoot "target\deps") -Filter "bcprov-jdk18on-*.jar" -ErrorAction SilentlyContinue | Select-Object -First 1

if (-not (Test-Path $classes)) { throw "Compile o projeto antes de gerar o instalador." }
if (-not (Test-Path $wixBin)) { throw "WiX Toolset 3.14 não encontrado." }
if (-not (Test-Path $dialogBmp)) { throw "Arte do instalador não encontrada (installer-dialog.bmp)." }
if (-not $bcJar) { throw "bcprov-jdk18on nao encontrado em target\deps. Rode: mvn dependency:copy-dependencies -DincludeArtifactIds=bcprov-jdk18on -DoutputDirectory=target/deps" }

$env:PATH = "$wixBin;$env:PATH"
# main.wxs lê este caminho via $(env.REVOLKOV_DIALOG_BMP) para pintar o fundo do assistente.
$env:REVOLKOV_DIALOG_BMP = $dialogBmp

# O jpackage falha (light.exe, código 216) quando reaproveita um diretório de
# trabalho sujo em %TEMP%; usar uma pasta própria e limpa evita isso.
if (Test-Path $temp) { Remove-Item -Recurse -Force $temp }
New-Item -ItemType Directory -Force -Path $inputDir, $dist | Out-Null

& (Join-Path $jdkBin "jar.exe") --create --file (Join-Path $inputDir "revolkov-vault.jar") --main-class com.revolkov.vault.Launcher -C $classes .
if ($LASTEXITCODE -ne 0) { throw "Falha ao criar o JAR do aplicativo." }

# O jpackage poe no classpath do app TODO jar que estiver na pasta de entrada
# (e assim que os jars do JavaFX chegam la). Basta copiar o do Bouncy Castle.
Copy-Item $bcJar.FullName -Destination $inputDir -Force
Write-Host "Dependencia empacotada: $($bcJar.Name)"
& (Join-Path $jdkBin "jpackage.exe") --type exe --name "REVOLKOV VAULT" --app-version $Version --vendor "Revolkov" --description "Cofre local de credenciais" --input $inputDir --main-jar "revolkov-vault.jar" --main-class com.revolkov.vault.Launcher --icon (Join-Path $classes "icons\revolkov.ico") --resource-dir $resources --temp $temp --dest $dist --win-menu --win-shortcut --win-dir-chooser --win-upgrade-uuid "F09C216E-2F35-4A80-A093-56815FB1D3E7"
if ($LASTEXITCODE -ne 0) { throw "Falha ao gerar o instalador." }

Write-Host "Instalador gerado: $(Join-Path $dist ("REVOLKOV VAULT-" + $Version + ".exe"))"
