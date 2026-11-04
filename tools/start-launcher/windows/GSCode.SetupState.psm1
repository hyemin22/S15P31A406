Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Get-GSCodeSetupDigest([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return 'absent' }
  if (Test-Path -LiteralPath $Path -PathType Leaf) { return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash }
  $prefix = [IO.Path]::GetFullPath($Path).TrimEnd('\') + '\'
  $lines = @(Get-ChildItem -LiteralPath $Path -File -Recurse -Force | Sort-Object FullName | ForEach-Object { $_.FullName.Substring($prefix.Length) + ':' + (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash })
  return $lines -join '|'
}

function ConvertTo-GSCodeSetupCanonical($Value) {
  if ($null -eq $Value) { return 'null' }
  if ($Value -is [pscustomobject]) {
    $pairs = @($Value.PSObject.Properties | Sort-Object Name -CaseSensitive | ForEach-Object { ($_.Name | ConvertTo-Json -Compress) + ':' + (ConvertTo-GSCodeSetupCanonical $_.Value) })
    return '{' + ($pairs -join ',') + '}'
  }
  if ($Value -is [array]) { return '[' + ((@($Value | ForEach-Object { ConvertTo-GSCodeSetupCanonical $_ })) -join ',') + ']' }
  return ConvertTo-Json -InputObject $Value -Compress -Depth 100
}

function Get-GSCodeSetupJsonSlot($Object, [string[]]$Keys) {
  $cursor = $Object
  foreach ($key in $Keys) {
    if ($null -eq $cursor -or $cursor -isnot [pscustomobject]) { return @{ exists = $false; value = $null } }
    $property = @($cursor.PSObject.Properties | Where-Object { $_.Name -ceq $key })
    if (-not $property.Count) { return @{ exists = $false; value = $null } }
    $cursor = $property[0].Value
  }
  return @{ exists = $true; value = $cursor }
}

function Set-GSCodeSetupJsonSlot($Object, [string[]]$Keys, $Slot) {
  $cursor = $Object
  for ($index = 0; $index -lt $Keys.Count - 1; $index++) {
    $key = $Keys[$index]
    $exact = @($cursor.PSObject.Properties | Where-Object { $_.Name -ceq $key })
    if (-not $exact.Count) {
      if (-not $Slot.exists) { return }
      if ($cursor.PSObject.Properties[$key]) { throw 'GSSETUP: 설정 키의 대소문자가 충돌해 자동 복원을 중단했습니다.' }
      $cursor | Add-Member -NotePropertyName $key -NotePropertyValue ([pscustomobject]@{})
    }
    if ($cursor.$key -isnot [pscustomobject]) { throw 'GSSETUP: 설정 구조가 변경되어 자동 복원을 중단했습니다. 백업을 확인해 주세요.' }
    $cursor = $cursor.$key
  }
  $key = $Keys[-1]
  $exact = @($cursor.PSObject.Properties | Where-Object { $_.Name -ceq $key })
  if ($Slot.exists) {
    if (-not $exact.Count -and $cursor.PSObject.Properties[$key]) { throw 'GSSETUP: 설정 키의 대소문자가 충돌해 자동 복원을 중단했습니다.' }
    $cursor | Add-Member -NotePropertyName $key -NotePropertyValue $Slot.value -Force
  } elseif ($exact.Count) { $cursor.PSObject.Properties.Remove($key) }
}

function Get-GSCodeSetupOwnedText([string]$Text, [string]$Kind, [string]$Key) {
  if ($Kind -eq 'dotenv') { $pattern = '(?m)^[ \t]*(?:export[ \t]+)?' + [regex]::Escape($Key) + '[ \t]*=[^\r\n]*(?:\r?\n|$)' }
  else { $pattern = '(?ms)^\[' + [regex]::Escape($Key) + '(?:\.[^\]\r\n]+)?\][ \t]*\r?\n.*?(?=^\[|\z)' }
  return @{ pattern = $pattern; value = ((@([regex]::Matches($Text, $pattern) | ForEach-Object { $_.Value })) -join '') }
}

function Get-GSCodeSetupRollbackContent($Entry, [string]$Before, [string]$After, [string]$Current) {
  if ($Entry.kind -eq 'json') {
    $old = if ($Before) { ConvertFrom-Json $Before } else { [pscustomobject]@{} }
    $installed = if ($After) { ConvertFrom-Json $After } else { [pscustomobject]@{} }
    $result = if ($Current) { ConvertFrom-Json $Current } else { [pscustomobject]@{} }
    foreach ($keys in $Entry.keys) {
      $original = Get-GSCodeSetupJsonSlot $old $keys
      $expected = Get-GSCodeSetupJsonSlot $installed $keys
      $now = Get-GSCodeSetupJsonSlot $result $keys
      $actualValue = ConvertTo-GSCodeSetupCanonical ([pscustomobject]$now)
      if ($actualValue -cne (ConvertTo-GSCodeSetupCanonical ([pscustomobject]$expected)) -and $actualValue -cne (ConvertTo-GSCodeSetupCanonical ([pscustomobject]$original))) { throw 'GSSETUP: GSCode 설정에 외부 변경이 있어 자동 복원을 중단했습니다. 현재 설정과 백업을 확인해 주세요.' }
      Set-GSCodeSetupJsonSlot $result $keys $original
      # 이번 설치가 만든 관리 항목의 부모만 비었을 때 제거한다.
      for ($depth = $keys.Count - 1; $depth -gt 0; $depth--) {
        $parentKeys = @($keys[0..($depth - 1)])
        $parent = Get-GSCodeSetupJsonSlot $result $parentKeys
        $oldParent = Get-GSCodeSetupJsonSlot $old $parentKeys
        if ($parent.exists -and $parent.value -is [pscustomobject] -and @($parent.value.PSObject.Properties).Count -eq 0 -and -not $oldParent.exists) { Set-GSCodeSetupJsonSlot $result $parentKeys @{ exists = $false; value = $null } }
      }
    }
    if ((ConvertTo-GSCodeSetupCanonical $result) -ceq (ConvertTo-GSCodeSetupCanonical $old)) { return $Before }
    return ConvertTo-Json -InputObject $result -Depth 100
  }
  $result = $Current
  foreach ($key in $Entry.keys) {
    $old = Get-GSCodeSetupOwnedText $Before $Entry.kind $key
    $installed = Get-GSCodeSetupOwnedText $After $Entry.kind $key
    $now = Get-GSCodeSetupOwnedText $result $Entry.kind $key
    if ($now.value.Trim() -cne $installed.value.Trim() -and $now.value.Trim() -cne $old.value.Trim()) { throw 'GSSETUP: GSCode 설정에 외부 변경이 있어 자동 복원을 중단했습니다. 현재 설정과 백업을 확인해 주세요.' }
    $result = [regex]::Replace($result, $now.pattern, '')
    if ($old.value) { $result = $result.TrimEnd() + [Environment]::NewLine + $old.value }
  }
  # 동일 내용은 원래 바이트·주석·배치를 사용한다.
  $oldOther = $Before; $newOther = $Current
  foreach ($key in $Entry.keys) {
    $part = Get-GSCodeSetupOwnedText $oldOther $Entry.kind $key; $oldOther = [regex]::Replace($oldOther, $part.pattern, '')
    $part = Get-GSCodeSetupOwnedText $newOther $Entry.kind $key; $newOther = [regex]::Replace($newOther, $part.pattern, '')
  }
  if ($oldOther.Trim() -ceq $newOther.Trim()) { return $Before }
  return $result
}

function Set-GSCodeSetupAtomicFile([string]$Path, [byte[]]$Bytes, [switch]$Remove) {
  # 교체 전에 같은 볼륨에 내용을 준비해 실패해도 원래 파일을 남긴다.
  if ($Remove) { if (Test-Path -LiteralPath $Path) { [IO.File]::Delete($Path) }; return }
  $parent = [IO.Path]::GetDirectoryName($Path)
  $null = [IO.Directory]::CreateDirectory($parent)
  $temporary = $Path + '.' + [Guid]::NewGuid().ToString('N') + '.restore'
  try {
    [IO.File]::WriteAllBytes($temporary, $Bytes)
    if ([IO.File]::Exists($Path)) { [IO.File]::Replace($temporary, $Path, ($temporary + '.previous')); [IO.File]::Delete($temporary + '.previous') }
    else { [IO.File]::Move($temporary, $Path) }
  } finally { if ([IO.File]::Exists($temporary)) { [IO.File]::Delete($temporary) } }
}

Export-ModuleMember -Function *-GSCodeSetup*
