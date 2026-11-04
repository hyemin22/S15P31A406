$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '../windows/GSCode.Launcher.psm1') -Force
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('gscode-status-file-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory $fixture
$path = Join-Path $fixture 'status.json'
function Equal($Actual, $Expected) { if ($Actual -cne $Expected) { throw "Expected [$Expected], got [$Actual]" } }
Add-Type -TypeDefinition @'
using System.IO;
using System.Threading;
using System.Threading.Tasks;
public static class GSCodeStatusReaderFixture {
  public static Task Hold(string path) {
    var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
    return Task.Run(() => { try { Thread.Sleep(200); } finally { stream.Dispose(); } });
  }
}
'@

Write-GSCodeJson $path @{state='before'}
$reading = [GSCodeStatusReaderFixture]::Hold($path)
Write-GSCodeJson $path @{state='requested'}
$reading.Wait()
Equal (Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json).state 'requested'
Write-Host 'PASS temporary reader lock is retried without failing app launch'

$reader = [IO.File]::Open($path, [IO.FileMode]::Open, [IO.FileAccess]::Read, ([IO.FileShare]::ReadWrite -bor [IO.FileShare]::Delete))
try {
  Write-GSCodeJson $path @{state='after'}
  $textReader = New-Object IO.StreamReader($reader)
  Equal ($textReader.ReadToEnd() | ConvertFrom-Json).state 'requested'
  Equal (Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json).state 'after'
} finally { $reader.Dispose() }
Write-Host 'PASS atomic replacement keeps the previous reader snapshot and new complete JSON'

$reader = [IO.File]::Open($path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
$timer = [Diagnostics.Stopwatch]::StartNew()
$rejected = $false
try { try { Write-GSCodeJson $path @{state='must-not-appear'} } catch { $rejected=$true } }
finally { $reader.Dispose() }
Equal $rejected $true
if ($timer.ElapsedMilliseconds -lt 900 -or $timer.ElapsedMilliseconds -gt 3000) { throw 'Persistent lock retry was not bounded' }
Equal (Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json).state 'after'
Equal @(Get-ChildItem -LiteralPath $fixture -Filter '*.tmp').Count 0
Write-Host 'PASS persistent lock fails within the limit and retains original JSON without temporary files'
Write-Host ('Fixture: ' + $fixture)
