# Monta a extensão para cada família de navegador a partir de src/:
#   build\chromium  -> Chrome, Edge, Opera GX ("Carregar sem compactação")
#   build\firefox   -> Firefox (about:debugging -> "Carregar extensão temporária", escolher manifest.json)
# O código é o mesmo; só o manifest.json muda (ver manifest.chromium.json / manifest.firefox.json).
#
# Com -Store, também gera os pacotes para enviar às lojas (ver docs\PUBLICAR-EXTENSAO.md):
#   build\store\revolkov-vault-chromium-<versão>.zip  (Chrome Web Store, Edge Add-ons, Opera Addons)
#   build\store\revolkov-vault-firefox-<versão>.zip   (addons.mozilla.org)
# O pacote Chromium das lojas vai SEM o campo "key": a loja dá o próprio ID e
# recusa manifesto com "key".
param([switch]$Store)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
foreach ($target in 'chromium', 'firefox') {
    $out = Join-Path $root "build\$target"
    if (Test-Path $out) { Remove-Item -Recurse -Force $out }
    New-Item -ItemType Directory -Force $out | Out-Null
    Copy-Item -Recurse -Path (Join-Path $root 'src\*') -Destination $out
    Copy-Item (Join-Path $root "manifest.$target.json") (Join-Path $out 'manifest.json')
    Write-Host "ok: $out"
}
if (-not $Store) { return }

$utf8 = New-Object System.Text.UTF8Encoding($false)
$storeDir = Join-Path $root 'build\store'
if (Test-Path $storeDir) { Remove-Item -Recurse -Force $storeDir }
New-Item -ItemType Directory -Force $storeDir | Out-Null
foreach ($target in 'chromium', 'firefox') {
    $stage = Join-Path $storeDir "stage-$target"
    Copy-Item -Recurse (Join-Path $root "build\$target") $stage
    $manifestPath = Join-Path $stage 'manifest.json'
    $text = [IO.File]::ReadAllText($manifestPath, $utf8)
    if ($target -eq 'chromium') {
        # Tira a linha "key": ...  (o resto do JSON fica igual)
        $text = ($text -split "`n" | Where-Object { $_ -notmatch '^\s*"key"\s*:' }) -join "`n"
        [IO.File]::WriteAllText($manifestPath, $text, $utf8)
    }
    $version = ($text | ConvertFrom-Json).version
    $zip = Join-Path $storeDir "revolkov-vault-$target-$version.zip"
    # Zip "à mão": o Compress-Archive do Windows PowerShell 5.1 grava caminhos
    # com "\", que a loja da Mozilla recusa. Aqui cada entrada usa "/".
    Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::Open($zip, [IO.Compression.ZipArchiveMode]::Create)
    try {
        $base = (Resolve-Path $stage).Path.TrimEnd('\') + '\'
        foreach ($file in Get-ChildItem -Recurse -File $stage) {
            $entry = $file.FullName.Substring($base.Length).Replace('\', '/')
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, $entry)
        }
    } finally {
        $archive.Dispose()
    }
    Remove-Item -Recurse -Force $stage
    Write-Host "pacote para a loja: $zip"
}
