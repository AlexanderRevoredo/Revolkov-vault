param(
    # Pasta de saída do revolkov-hello.exe (padrão: target\hello, onde o app o encontra em desenvolvimento).
    [string]$OutDir = ""
)

# Compila o auxiliar do Windows Hello (native\windows-hello\HelloHelper.cs) com o
# compilador C# do .NET Framework que já vem no Windows: nada a baixar ou instalar.
$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $OutDir) { $OutDir = Join-Path $projectRoot "target\hello" }
$fw = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
$wm = "C:\Windows\System32\WinMetadata"
$csc = Join-Path $fw "csc.exe"
if (-not (Test-Path $csc)) { throw "Compilador C# do .NET Framework nao encontrado ($csc)." }
foreach ($w in "Windows.Foundation.winmd", "Windows.Security.winmd", "Windows.Storage.winmd") {
    if (-not (Test-Path (Join-Path $wm $w))) { throw "Metadados do Windows ausentes: $w" }
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$out = Join-Path $OutDir "revolkov-hello.exe"
& $csc /nologo /target:exe /platform:anycpu /optimize+ "/out:$out" `
    "/r:$fw\System.Runtime.dll" "/r:$fw\System.Threading.Tasks.dll" `
    "/r:$wm\Windows.Foundation.winmd" "/r:$wm\Windows.Security.winmd" "/r:$wm\Windows.Storage.winmd" `
    (Join-Path $projectRoot "native\windows-hello\HelloHelper.cs")
if ($LASTEXITCODE -ne 0) { throw "Falha ao compilar o auxiliar do Windows Hello." }
Write-Host "Auxiliar do Windows Hello: $out"
