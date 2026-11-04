Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Get-GSCodeDockerDesktopPath {
  foreach ($path in @((Join-Path $env:LOCALAPPDATA 'Programs/DockerDesktop/Docker Desktop.exe'), (Join-Path $env:ProgramFiles 'Docker/Docker/Docker Desktop.exe'))) {
    if (Test-Path -LiteralPath $path -PathType Leaf) { return $path }
  }
  return ''
}

function Invoke-GSCodeContainerProbe([string]$File, [string]$Arguments) {
  $start = New-Object Diagnostics.ProcessStartInfo
  $start.FileName = $File
  $start.Arguments = $Arguments
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  # 개인·운영 서버를 가리키는 사용자 환경변수와 context를 설치 확인에 사용하지 않는다.
  $start.EnvironmentVariables['DOCKER_CONTEXT'] = ''
  $start.EnvironmentVariables['DOCKER_HOST'] = ''
  $start.EnvironmentVariables['DOCKER_TLS_VERIFY'] = ''
  $start.EnvironmentVariables['DOCKER_CERT_PATH'] = ''
  $start.EnvironmentVariables['WSL_UTF8'] = '1'
  $process = [Diagnostics.Process]::Start($start)
  $output = $process.StandardOutput.ReadToEndAsync()
  $errors = $process.StandardError.ReadToEndAsync()
  try {
    if (-not $process.WaitForExit(10000)) { $process.Kill(); return '' }
    if ($process.ExitCode -ne 0) { return '' }
    return $output.Result.Replace([string][char]0, '').Trim()
  } finally { $process.Dispose() }
}

function Test-GSCodeDockerWslBackend {
  foreach ($name in @('settings-store.json', 'settings.json')) {
    $path = Join-Path $env:APPDATA ('Docker/' + $name)
    if (Test-Path -LiteralPath $path -PathType Leaf) {
      $settings = Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
      $property = $settings.PSObject.Properties['wslEngineEnabled']
      # 키가 없으면 기본값을 단정하지 않고 뒤의 실행 중 WSL·엔진 검사로 확인한다.
      return ($null -eq $property -or $property.Value -eq $true)
    }
  }
  return $true
}

function Get-GSCodeContainerRuntime {
  $result = [ordered]@{ installed = $false; running = $false }
  $desktop = Get-GSCodeDockerDesktopPath
  if (-not $desktop) { return [pscustomobject]$result }
  $result.installed = $true
  # 설치된 Desktop의 CLI만 쓴다. PATH의 임의 CLI나 원격 daemon은 검사하지 않는다.
  $docker = Join-Path ([IO.Path]::GetDirectoryName($desktop)) 'resources/bin/docker.exe'
  if (-not (Test-Path -LiteralPath $docker -PathType Leaf)) { return [pscustomobject]$result }
  try {
    if (-not (Test-GSCodeDockerWslBackend)) { return [pscustomobject]$result }
    $osType = Invoke-GSCodeContainerProbe $docker '--host npipe:////./pipe/dockerDesktopLinuxEngine info --format {{.OSType}}'
    if ($osType -eq 'linux') {
      $system = if ([Environment]::Is64BitOperatingSystem -and -not [Environment]::Is64BitProcess) { 'Sysnative' } else { 'System32' }
      $distros = Invoke-GSCodeContainerProbe (Join-Path $env:WINDIR ($system + '/wsl.exe')) '--list --running --quiet'
      $result.running = @($distros -split '\r?\n' | Where-Object { $_.Trim() -eq 'docker-desktop' }).Count -gt 0
    }
  } catch { $result.running = $false }
  return [pscustomobject]$result
}

Export-ModuleMember -Function Get-GSCodeContainerRuntime
