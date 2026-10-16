param(
    [string]$Version = ""
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path

# --- Versao: vem do pom.xml (unica fonte), salvo se passada com -Version ---
$pomVersion = ([xml](Get-Content (Join-Path $projectRoot "pom.xml") -Raw -Encoding UTF8)).project.version
if (-not $Version) { $Version = $pomVersion }
if ($Version -notmatch '^\d{1,3}\.\d{1,3}\.\d{1,5}$') {
    throw "Versao '$Version' invalida: o instalador do Windows so aceita x.y.z numerico."
}
# O app compilado precisa ser desta versao (senao o instalador diria uma
# versao e o app mostraria outra). Rode "mvn clean package" antes.
$builtVersionFile = Join-Path $projectRoot "target\classes\app-version.properties"
$builtVersion = if (Test-Path $builtVersionFile) {
    ((Get-Content $builtVersionFile | Where-Object { $_ -match '^version=' }) -replace '^version=', '').Trim()
} else { "" }
if ($builtVersion -ne $Version) {
    throw "target\classes e da versao '$builtVersion', mas o instalador seria '$Version'. Rode: mvn clean package"
}
Write-Host "Versao do instalador: $Version"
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
$depsDir = Join-Path $projectRoot "target\deps"
# Gerados por "mvn clean package" (maven-dependency-plugin): JavaFX + Bouncy Castle.
$depJars = @(Get-ChildItem $depsDir -Filter "*.jar" -ErrorAction SilentlyContinue)
$bcJar = $depJars | Where-Object { $_.Name -like "bcprov-jdk18on-*.jar" } | Select-Object -First 1
$fxJar = $depJars | Where-Object { $_.Name -like "javafx-graphics-*-win.jar" } | Select-Object -First 1

if (-not (Test-Path $classes)) { throw "Compile o projeto antes de gerar o instalador." }
if (-not (Test-Path $wixBin)) { throw "WiX Toolset 3.14 não encontrado." }
if (-not (Test-Path $dialogBmp)) { throw "Arte do instalador não encontrada (installer-dialog.bmp)." }
if (-not $bcJar -or -not $fxJar) { throw "Dependencias ausentes em target\deps (Bouncy Castle e JavaFX). Rode: mvn clean package" }

$env:PATH = "$wixBin;$env:PATH"
# main.wxs lê este caminho via $(env.REVOLKOV_DIALOG_BMP) para pintar o fundo do assistente.
$env:REVOLKOV_DIALOG_BMP = $dialogBmp

# O jpackage falha (light.exe, código 216) quando reaproveita um diretório de
# trabalho sujo em %TEMP%; usar uma pasta própria e limpa evita isso.
if (Test-Path $temp) { Remove-Item -Recurse -Force $temp }
if (Test-Path $inputDir) { Remove-Item -Recurse -Force $inputDir }
New-Item -ItemType Directory -Force -Path $inputDir, $dist | Out-Null

& (Join-Path $jdkBin "jar.exe") --create --file (Join-Path $inputDir "revolkov-vault.jar") --main-class com.revolkov.vault.Launcher -C $classes .
if ($LASTEXITCODE -ne 0) { throw "Falha ao criar o JAR do aplicativo." }

# O jpackage poe no classpath do app TODO jar que estiver na pasta de entrada
# (e assim que os jars do JavaFX chegam la). Basta copiar o do Bouncy Castle.
foreach ($jar in $depJars) {
    Copy-Item $jar.FullName -Destination $inputDir -Force
    Write-Host "Dependencia empacotada: $($jar.Name)"
}
# Auxiliar do Windows Hello (revolkov-hello.exe): vai para a pasta do app, ao
# lado dos .jar, onde o WindowsHelloBridge o procura. Sem ele, o recurso some.
& (Join-Path $projectRoot "build-hello.ps1") -OutDir $inputDir
# Relé da extensão do navegador: um segundo executável (revolkov-bridge.exe)
# ao lado do REVOLKOV VAULT.exe. O app registra esse .exe nos navegadores
# quando a integração é ligada (ver bridge.HostRegistration).
# Nome diferente do executável de propósito: na pasta de recursos, o jpackage
# lê "<executável>.properties" como modelo de informações de versão.
$bridgeLauncher = Join-Path $resources "bridge-launcher.properties"
if (-not (Test-Path $bridgeLauncher)) { throw "bridge-launcher.properties não encontrado em packaging-resources." }
& (Join-Path $jdkBin "jpackage.exe") --type exe --name "REVOLKOV VAULT" --app-version $Version --vendor "Revolkov" --description "Cofre local de credenciais" --input $inputDir --main-jar "revolkov-vault.jar" --main-class com.revolkov.vault.Launcher --icon (Join-Path $classes "icons\revolkov.ico") --resource-dir $resources --temp $temp --dest $dist --win-menu --win-shortcut --win-dir-chooser --win-upgrade-uuid "F09C216E-2F35-4A80-A093-56815FB1D3E7" --add-launcher "revolkov-bridge=$bridgeLauncher"
if ($LASTEXITCODE -ne 0) { throw "Falha ao gerar o instalador." }

Write-Host "Instalador gerado: $(Join-Path $dist ("REVOLKOV VAULT-" + $Version + ".exe"))"
