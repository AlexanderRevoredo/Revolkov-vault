# Registra (ou remove, com -Uninstall) o host nativo "com.revolkov.vault" para
# Chrome, Edge, Opera / Opera GX (estes dois pela chave do Chrome) e Firefox,
# SÓ para o usuário atual (HKCU,
# sem administrador). Versão de DESENVOLVIMENTO: o host é um .bat que roda o
# relé (com.revolkov.vault.bridge.BridgeRelay) a partir de target\classes.
# O instalador vai fazer o mesmo com um revolkov-bridge.exe (etapa 5).
#
# Segurança: os manifestos só aceitam as extensões listadas em
# extension-ids.json. O navegador recusa qualquer outra extensão que tente
# chamar este host.
#
#   .\register-native-host.ps1                  # registra, usando o cofre de sempre
#   .\register-native-host.ps1 -VaultDir C:\tmp\cofre-teste   # aponta para um cofre de TESTE
#   .\register-native-host.ps1 -Uninstall       # desfaz tudo
param(
    [switch]$Uninstall,
    [string]$VaultDir,
    [string]$Java
)
$ErrorActionPreference = 'Stop'

$root = $PSScriptRoot
$project = Split-Path $root -Parent
$ids = Get-Content -Raw (Join-Path $root 'extension-ids.json') | ConvertFrom-Json
$hostName = $ids.hostName
$outDir = Join-Path $env:LOCALAPPDATA 'REVOLKOV VAULT\native-host'

# O Opera e o Opera GX leem a chave do CHROME (conferido no Opera GX 136: o
# programa dele só conhece Google\Chrome e Chromium). O Edge tem a própria.
$chromiumKeys = @(
    'HKCU:\Software\Google\Chrome\NativeMessagingHosts',
    'HKCU:\Software\Microsoft\Edge\NativeMessagingHosts'
)
# Chaves que versões antigas deste script criavam à toa: só são limpas no -Uninstall.
$legacyKeys = @(
    'HKCU:\Software\Opera Software\Opera Stable\NativeMessagingHosts',
    'HKCU:\Software\Opera Software\Opera GX Stable\NativeMessagingHosts'
)
$firefoxKey = 'HKCU:\Software\Mozilla\NativeMessagingHosts'

if ($Uninstall) {
    foreach ($k in $chromiumKeys + $legacyKeys + $firefoxKey) {
        $full = Join-Path $k $hostName
        if (Test-Path $full) { Remove-Item -Force $full; Write-Host "removido: $full" }
    }
    if (Test-Path $outDir) { Remove-Item -Recurse -Force $outDir; Write-Host "removido: $outDir" }
    return
}

$classes = Join-Path $project 'target\classes'
if (-not (Test-Path (Join-Path $classes 'com\revolkov\vault\bridge\BridgeRelay.class'))) {
    throw "Compile antes (mvn compile): não achei o BridgeRelay em $classes"
}
if (-not $Java) { $Java = (Get-Command java -ErrorAction Stop).Source }

New-Item -ItemType Directory -Force $outDir | Out-Null
$utf8 = New-Object System.Text.UTF8Encoding($false)   # sem BOM: o navegador lê JSON puro

# O relé: JVM pequena e rápida (só socket e JSON, sem JavaFX).
$vaultArg = ''
if ($VaultDir) { $vaultArg = " `"-Dvault.dir=$VaultDir`"" }
$bat = Join-Path $outDir 'revolkov-bridge.bat'
$batText = "@echo off`r`n`"$Java`" -Xshare:auto -XX:TieredStopAtLevel=1 -Xmx32m$vaultArg -cp `"$classes`" com.revolkov.vault.bridge.BridgeRelay %*`r`n"
[IO.File]::WriteAllText($bat, $batText, $utf8)

$chromium = [ordered]@{
    name            = $hostName
    description     = 'REVOLKOV VAULT'
    path            = $bat
    type            = 'stdio'
    allowed_origins = @($ids.chromium | ForEach-Object { "chrome-extension://$_/" })
}
$firefox = [ordered]@{
    name               = $hostName
    description        = 'REVOLKOV VAULT'
    path               = $bat
    type               = 'stdio'
    allowed_extensions = @($ids.firefox)
}
$chromiumJson = Join-Path $outDir 'chromium.json'
$firefoxJson = Join-Path $outDir 'firefox.json'
[IO.File]::WriteAllText($chromiumJson, ($chromium | ConvertTo-Json), $utf8)
[IO.File]::WriteAllText($firefoxJson, ($firefox | ConvertTo-Json), $utf8)

foreach ($k in $chromiumKeys) {
    $full = Join-Path $k $hostName
    New-Item -Force $full | Out-Null
    Set-ItemProperty -Path $full -Name '(default)' -Value $chromiumJson
    Write-Host "registrado: $full"
}
$full = Join-Path $firefoxKey $hostName
New-Item -Force $full | Out-Null
Set-ItemProperty -Path $full -Name '(default)' -Value $firefoxJson
Write-Host "registrado: $full"
Write-Host "Pronto. Reinicie o navegador se ele já estava aberto."
