param(
    [string]$Version = "1.6.1",
    [int]$WindowHours = 48,
    [int]$BackstopDays = 7
)

# Gera um instalador de AVALIACAO do REVOLKOV VAULT: o app so abre por
# $WindowHours a partir da PRIMEIRA execucao, com um limite absoluto ($BackstopDays)
# gravado no proprio build. Ver com.revolkov.vault.service.TrialGate.
#
# NAO e DRM. Contornavel (relogio do sistema, apagar ~/password-manager/.trial).
# Serve para um teste com prazo combinado.
#
# Instala como "REVOLKOV VAULT (teste 48h)", com UpgradeCode proprio, entao
# nao colide com uma instalacao normal do REVOLKOV VAULT na mesma maquina.

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$jdkBin = "C:\Program Files\Java\jdk-21\bin"
$wixBin = "C:\Program Files (x86)\WiX Toolset v3.14\bin"
$classes = Join-Path $projectRoot "target\classes"
$inputDir = Join-Path $projectRoot "target\jpackage-input"
$temp = Join-Path $projectRoot "target\jpackage-temp-trial"
$trialStage = Join-Path $projectRoot "target\trial-stage"
$dist = Join-Path $projectRoot "dist"
$resources = Join-Path $projectRoot "packaging-resources"
$dialogBmp = Join-Path $resources "installer-dialog.bmp"
$bcJar = Get-ChildItem (Join-Path $projectRoot "target\deps") -Filter "bcprov-jdk18on-*.jar" -ErrorAction SilentlyContinue | Select-Object -First 1

if (-not (Test-Path $classes)) { throw "Compile o projeto antes de gerar o instalador." }
if (-not (Test-Path $wixBin)) { throw "WiX Toolset 3.14 nao encontrado." }
if (-not (Test-Path $dialogBmp)) { throw "Arte do instalador nao encontrada (installer-dialog.bmp)." }
if (-not $bcJar) { throw "bcprov-jdk18on nao encontrado em target\deps." }

$env:PATH = "$wixBin;$env:PATH"
$env:REVOLKOV_DIALOG_BMP = $dialogBmp

if (Test-Path $temp) { Remove-Item -Recurse -Force $temp }
if (Test-Path $trialStage) { Remove-Item -Recurse -Force $trialStage }
New-Item -ItemType Directory -Force -Path $inputDir, $dist, $trialStage | Out-Null

# --- trial.properties: instante absoluto (backstop) + janela em horas ---
$nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$hardExpiry = $nowMs + ([int64]$BackstopDays * 86400 * 1000)
$hardExpiryLocal = [DateTimeOffset]::FromUnixTimeMilliseconds($hardExpiry).LocalDateTime
$trialProps = @(
    "# Gerado por package-trial.ps1 em $(Get-Date -Format o)",
    "windowHours=$WindowHours",
    "hardExpiry=$hardExpiry"
) -join "`r`n"
Set-Content -Path (Join-Path $trialStage "trial.properties") -Value $trialProps -Encoding ASCII
Write-Host ("Janela: {0}h a partir do 1o uso  |  limite absoluto: {1}" -f $WindowHours, $hardExpiryLocal)

# --- monta o jar do app a partir das classes compiladas ---
& (Join-Path $jdkBin "jar.exe") --create --file (Join-Path $inputDir "revolkov-vault.jar") --main-class com.revolkov.vault.Launcher -C $classes .
if ($LASTEXITCODE -ne 0) { throw "Falha ao criar o JAR do aplicativo." }
# adiciona /trial.properties na raiz do jar (sem sujar target\classes)
& (Join-Path $jdkBin "jar.exe") --update --file (Join-Path $inputDir "revolkov-vault.jar") -C $trialStage "trial.properties"
if ($LASTEXITCODE -ne 0) { throw "Falha ao embutir trial.properties no JAR." }

Copy-Item $bcJar.FullName -Destination $inputDir -Force
Write-Host "Dependencia empacotada: $($bcJar.Name)"

& (Join-Path $jdkBin "jpackage.exe") --type exe --name "REVOLKOV VAULT (teste 48h)" --app-version $Version --vendor "Revolkov" --description "Cofre local de credenciais - versao de avaliacao" --input $inputDir --main-jar "revolkov-vault.jar" --main-class com.revolkov.vault.Launcher --icon (Join-Path $classes "icons\revolkov.ico") --resource-dir $resources --temp $temp --dest $dist --win-menu --win-shortcut --win-dir-chooser --win-upgrade-uuid "B7E2D5A9-3C41-4F8E-9A6D-1E7C4B2F8D30"
if ($LASTEXITCODE -ne 0) { throw "Falha ao gerar o instalador de avaliacao." }

# nao deixa o trial.properties dentro do jar de input (o proximo build normal
# reaproveita revolkov-vault.jar; a trava nao pode vazar para um build de release)
Remove-Item -Recurse -Force $trialStage
Remove-Item (Join-Path $inputDir "revolkov-vault.jar") -Force
Write-Host ""
Write-Host "Instalador de avaliacao: $(Join-Path $dist ('REVOLKOV VAULT (teste 48h)-' + $Version + '.exe'))"
