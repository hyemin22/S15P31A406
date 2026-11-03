# GSCode planning preview (Windows PowerShell 5.1+ / PowerShell 7). No packages, no admin rights, no network.
# Fills the one HTML template (assets/preview-template.html) with the current choices and writes ONE static page.
# All user-facing (Korean) text comes from UTF-8 JSON (assets/legacy-dashboard-preview-example.json, optional -Spec overrides),
# so this file stays ASCII-only and parses the same under any console code page.
# The page follows the GSC X design (template frontend/src/components/x/DESIGN.md): assets/preview-theme.css supplies the --x-* tokens,
# and it shows only the service body (no top navigation bar, side menu, platform header, logo or account menu).
#
# First call creates the page (prints one JSON line: {"path","url","dir","created":true,"revision":1,...}):
#   powershell -NoProfile -ExecutionPolicy Bypass -File preview.ps1 -Stage features
# Every later call updates THE SAME file in place; arguments left out keep their previous value:
#   powershell -NoProfile -ExecutionPolicy Bypass -File preview.ps1 -Preview <path> -Stage design -Features trend,departments
#   powershell -NoProfile -ExecutionPolicy Bypass -File preview.ps1 -Preview <path> -Stage final -Design one-screen
#   -CompareMode switch|all: switch A/B/C (default), or show all for snapshot-only preview panes.
#   stages: features (feature examples) | design (candidates A, B, C) | final (the chosen app design)
#   designs: one-screen | tabs | analysis | multi-view; -Layouts one-screen,analysis selects app views.
#   -Note <text>   change request shown on the page ('' clears it)
#   -Spec <file>   UTF-8 JSON merged over the current text and sample data (title, kpis, trend.chart = line|bar, ...)
#                  custom = [names] adds one panel per feature the user typed in (shown after the chosen features)
#   -OutDir <dir>  parent directory for a new page; default is the system temp directory
# A new page goes into a NEW folder named gscode-preview-<random>/preview.html.
#
# Clean up (deletes only a gscode-preview-* folder that holds nothing but the preview page):
#   powershell -NoProfile -ExecutionPolicy Bypass -File preview.ps1 -Cleanup <dir or preview.html path>
param(
  [string]$Stage = '',
  [string]$Features = '',
  [string]$Design = '',
  [string]$Layouts = '',
  [ValidateSet('', 'switch', 'all')][string]$CompareMode = '',
  [string]$Note = '',
  [string]$Spec = '',
  [string]$Preview = '',
  [string]$OutDir = '',
  [string]$Cleanup = ''
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
$Prefix = 'gscode-preview-'
$PageName = 'preview.html'
$AllStages = @('features', 'design', 'final')
$AllDesigns = @('one-screen', 'tabs', 'analysis')
$AllFeatures = @('kpi', 'trend', 'departments', 'table')
$Inv = [Globalization.CultureInfo]::InvariantCulture
$Utf8 = New-Object System.Text.UTF8Encoding($false)
$StateRx = '(?s)<script type="application/json" id="gscode-preview-state">(.*?)</script>'

function Out-Json($obj) { [Console]::Out.WriteLine((ConvertTo-Json -InputObject $obj -Depth 5 -Compress)) }
function Fail([string]$msg) { Out-Json @{ error = $msg }; exit 2 }

# ---------- cleanup ----------
if ($Cleanup) {
  $target = $Cleanup
  if ((Test-Path -LiteralPath $target -PathType Leaf) -and (Split-Path -Leaf $target) -eq $PageName) { $target = Split-Path -Parent $target }
  if (-not (Test-Path -LiteralPath $target -PathType Container)) { Out-Json @{ cleaned = $false; reason = 'not_found' }; exit 0 }
  $item = Get-Item -LiteralPath $target -Force
  if (-not $item.Name.StartsWith($Prefix)) { Fail 'refusing to delete: folder name does not start with gscode-preview-' }
  if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { Fail 'refusing to delete: folder is a link' }
  $children = @(Get-ChildItem -LiteralPath $item.FullName -Force)
  foreach ($c in $children) {
    if ($c.PSIsContainer -or ($c.Attributes -band [IO.FileAttributes]::ReparsePoint) -or ($c.Name -notin $PageName, ($PageName + '.tmp'))) {
      Fail ('refusing to delete: unexpected entry ' + $c.Name)
    }
  }
  foreach ($c in $children) { Remove-Item -LiteralPath $c.FullName -Force }
  Remove-Item -LiteralPath $item.FullName -Force
  Out-Json @{ cleaned = $true; removed_files = $children.Count }
  exit 0
}

# ---------- current state: a new page, or the state block of the existing one ----------
function Read-JsonFile([string]$p) { [IO.File]::ReadAllText($p, $Utf8) | ConvertFrom-Json }
function Split-List([string]$s) { @($s -split '[,\s]+' | Where-Object { $_ } | ForEach-Object { $_.ToLowerInvariant() }) }
$assets = Join-Path (Split-Path -Parent $PSScriptRoot) 'assets'
if ($Preview) {
  if (-not (Test-Path -LiteralPath $Preview -PathType Leaf)) { Fail 'preview file not found' }
  $file = Get-Item -LiteralPath $Preview -Force
  if ($file.Name -ne $PageName -or -not $file.Directory.Name.StartsWith($Prefix)) { Fail 'not a gscode preview page' }
  $m = [regex]::Match([IO.File]::ReadAllText($file.FullName, $Utf8), $StateRx)
  if (-not $m.Success) { Fail 'preview state block not found' }
  $old = $m.Groups[1].Value | ConvertFrom-Json
  $S = $old.spec; $stageV = [string]$old.stage; $feats = @($old.features); $designV = [string]$old.design; $noteV = [string]$old.note
  $compareV = if ($old.PSObject.Properties['comparison']) { [string]$old.comparison } else { 'switch' }
  $views = if ($old.PSObject.Properties['designViews']) { @($old.designViews) } else { @() }
  $rev = [int]$old.revision; $path = $file.FullName; $created = $false
} else {
  $S = Read-JsonFile (Join-Path $assets 'legacy-dashboard-preview-example.json')
  $compareV = 'switch'
  $views = @()
  $stageV = 'features'; $feats = $AllFeatures; $designV = ''; $noteV = ''; $rev = 0; $path = $null; $created = $true
}

# Old preview pages may not have newly added comparison text.
$defaults = Read-JsonFile (Join-Path $assets 'legacy-dashboard-preview-example.json')
foreach ($property in $defaults.text.PSObject.Properties) {
  if (-not $S.text.PSObject.Properties[$property.Name]) { $S.text | Add-Member -NotePropertyName $property.Name -NotePropertyValue $property.Value }
}
if ($CompareMode) { $compareV = $CompareMode }

# ---------- apply this call's changes ----------
if ($Spec) {
  if (-not (Test-Path -LiteralPath $Spec -PathType Leaf)) { Fail 'spec file not found' }
  $over = Read-JsonFile $Spec
  foreach ($p in $over.PSObject.Properties) {
    $cur = $S.PSObject.Properties[$p.Name]
    if ($cur -and $cur.Value -is [PSCustomObject] -and $p.Value -is [PSCustomObject]) {
      foreach ($q in $p.Value.PSObject.Properties) { $cur.Value | Add-Member -NotePropertyName $q.Name -NotePropertyValue $q.Value -Force }
    } else { $S | Add-Member -NotePropertyName $p.Name -NotePropertyValue $p.Value -Force }
  }
}
if ($PSBoundParameters.ContainsKey('Features')) {
  $seen = @{}
  $feats = @(Split-List $Features | Where-Object { if ($seen.ContainsKey($_)) { $false } else { $seen[$_] = $true; $true } })
  foreach ($f in $feats) { if ($AllFeatures -notcontains $f) { Fail "unknown feature: $f" } }
}
if ($PSBoundParameters.ContainsKey('Stage')) {
  $stageV = $Stage.ToLowerInvariant()
  if ($AllStages -notcontains $stageV) { Fail "unknown stage: $Stage" }
}
if ($PSBoundParameters.ContainsKey('Design')) {
  $designV = $Design.ToLowerInvariant()
  if ($designV -and $designV -ne 'multi-view' -and $AllDesigns -notcontains $designV) { Fail "unknown design: $Design" }
  if ($designV -ne 'multi-view') { $views = @() }
}
if ($PSBoundParameters.ContainsKey('Layouts')) {
  $views = @(Split-List $Layouts | Select-Object -Unique)
  foreach ($view in $views) { if ($AllDesigns -notcontains $view) { Fail "unknown app layout: $view" } }
}
if ($PSBoundParameters.ContainsKey('Note')) { $noteV = $Note.Trim() }
if (-not $feats.Count) { Fail 'select at least one feature' }
if ($stageV -eq 'final' -and -not $designV) { Fail 'final stage needs -Design' }
if ($stageV -eq 'final' -and $designV -eq 'multi-view' -and $views.Count -lt 2) { Fail 'multi-view needs at least two -Layouts' }
$rev += 1
$time = (Get-Date).ToString('HH:mm', $Inv)

# ---------- HTML building blocks (every text goes through Esc) ----------
function Esc($s) { [System.Net.WebUtility]::HtmlEncode([string]$s) }
function Num([double]$x) { $x.ToString('0.#', $Inv) }
$Unit = [string]$S.unit
function Fmt([double]$v, [double]$step) { if ($step -lt 1) { $v.ToString('0.0', $Inv) + $Unit } else { $v.ToString('0', $Inv) + $Unit } }
function Panel([string]$title, [string]$inner) { '<section class="card panel"><h4>' + (Esc $title) + '</h4>' + $inner + '</section>' }

function Kpis([bool]$two) {
  $cards = foreach ($k in @($S.kpis | Select-Object -First 4)) {
    $delta = if ($k.delta) { '<span class="k-delta">' + (Esc $k.delta) + '</span>' } else { '' }
    '<div class="card kpi"><span class="k-label">' + (Esc $k.label) + '</span><b class="k-value">' + (Esc $k.value) + '</b>' + $delta + '</div>'
  }
  '<div class="kpis' + $(if ($two) { ' k2' } else { '' }) + '">' + (@($cards) -join '') + '</div>'
}
function TrendSvg([bool]$wide = $false) {
  $vals = @($S.trend.values | ForEach-Object { [double]$_ }); $labs = @($S.trend.labels | ForEach-Object { [string]$_ })
  $n = $vals.Count; $bars = ([string]$S.trend.chart) -eq 'bar'
  $W = $(if ($wide) { 960 } else { 520 }); $Ht = $(if ($wide) { 250 } else { 230 }); $l = 52; $r = 14; $t = 12; $b = 30; $pw = $W - $l - $r; $ph = $Ht - $t - $b
  $out = New-Object System.Text.StringBuilder
  [void]$out.Append('<svg viewBox="0 0 ' + $W + ' ' + $Ht + '" role="img" aria-label="' + (Esc $S.trend.title) + '">')
  if (-not $n) { return $out.Append('</svg>').ToString() }
  $lo = ($vals | Measure-Object -Minimum).Minimum; $hi = ($vals | Measure-Object -Maximum).Maximum
  if ($bars) { $lo = [Math]::Min(0, $lo) }
  $raw = [Math]::Max(($hi - $lo) / 3, 1e-9); $mag = [Math]::Pow(10, [Math]::Floor([Math]::Log10($raw)))
  $step = @(1, 2, 2.5, 5, 10) | ForEach-Object { $_ * $mag } | Where-Object { $_ -ge $raw } | Select-Object -First 1
  $min = [Math]::Floor($lo / $step) * $step; $max = [Math]::Ceiling($hi / $step) * $step; if ($max -le $min) { $max = $min + $step }
  for ($v = $min; $v -le $max + $step / 2; $v += $step) {
    $yy = $t + $ph - ($v - $min) / ($max - $min) * $ph
    [void]$out.Append('<line class="gl" x1="' + (Num $l) + '" y1="' + (Num $yy) + '" x2="' + (Num ($l + $pw)) + '" y2="' + (Num $yy) + '"/>')
    [void]$out.Append('<text class="tick" x="' + (Num ($l - 8)) + '" y="' + (Num ($yy + 4)) + '" text-anchor="end">' + (Esc (Fmt $v $step)) + '</text>')
  }
  $xs = @(); $ys = @()
  for ($i = 0; $i -lt $n; $i++) {
    $xs += $(if ($bars) { $l + ($i + 0.5) * $pw / $n } elseif ($n -eq 1) { $l + $pw / 2 } else { $l + $i * $pw / ($n - 1) })
    $ys += $t + $ph - ($vals[$i] - $min) / ($max - $min) * $ph
  }
  $base = $t + $ph
  if ($bars) {
    $bw = [Math]::Min(36, $pw / $n * 0.6)
    for ($i = 0; $i -lt $n; $i++) {
      $cls = if ($vals[$i] -eq $hi) { 'vb top' } else { 'vb' }
      [void]$out.Append('<rect class="' + $cls + '" x="' + (Num ($xs[$i] - $bw / 2)) + '" y="' + (Num $ys[$i]) + '" width="' + (Num $bw) + '" height="' + (Num ($base - $ys[$i])) + '" rx="3"/>')
    }
  } else {
    $pts = @(for ($i = 0; $i -lt $n; $i++) { (Num $xs[$i]) + ',' + (Num $ys[$i]) }) -join ' '
    [void]$out.Append('<path class="area" d="M' + (Num $xs[0]) + ',' + (Num $base) + ' L' + $pts + ' L' + (Num $xs[$n - 1]) + ',' + (Num $base) + ' Z"/>')
    [void]$out.Append('<polyline class="ln" points="' + $pts + '"/>')
    for ($i = 0; $i -lt $n; $i++) { [void]$out.Append('<circle class="dot" cx="' + (Num $xs[$i]) + '" cy="' + (Num $ys[$i]) + '" r="4.5"/>') }
  }
  $every = [Math]::Max(1, [Math]::Ceiling($n / 12))
  for ($i = 0; $i -lt $n -and $i -lt $labs.Count; $i++) {
    if (($i % $every) -eq 0 -or $i -eq $n - 1) { [void]$out.Append('<text class="xl" x="' + (Num $xs[$i]) + '" y="' + (Num ($base + 20)) + '" text-anchor="middle">' + (Esc $labs[$i]) + '</text>') }
  }
  $out.Append('</svg>').ToString()
}
function DeptBars {
  $names = @($S.departments.names | Select-Object -First 8); $vals = @($S.departments.values | Select-Object -First 8 | ForEach-Object { [double]$_ })
  if (-not $vals.Count) { return '' }
  $max = [Math]::Max(($vals | Measure-Object -Maximum).Maximum, 1e-9)
  $rows = for ($i = 0; $i -lt $vals.Count; $i++) {
    $cls = if ($vals[$i] -eq $max) { 'hb-fill top' } else { 'hb-fill' }
    '<div class="hbar"><span class="hb-name">' + (Esc $names[$i]) + '</span><span class="hb-track"><span class="' + $cls + '" style="width:' + (Num ([Math]::Max(0, $vals[$i]) / $max * 100)) + '%"></span></span><b class="hb-val">' + (Esc ($vals[$i].ToString('0.0', $Inv) + $Unit)) + '</b></div>'
  }
  '<div class="hbars">' + (@($rows) -join '') + '</div>'
}
function DetailTable {
  $head = (@($S.table.columns) | ForEach-Object { '<th>' + (Esc $_) + '</th>' }) -join ''
  $body = foreach ($row in @($S.table.rows)) {
    $cells = foreach ($v in @($row)) {
      $cls = ''
      if ([string]$v -match '^(\d+)%$') { $p = [int]$Matches[1]; $cls = if ($p -ge 100) { ' class="good"' } elseif ($p -lt 90) { ' class="warn"' } else { '' } }
      '<td' + $cls + '>' + (Esc $v) + '</td>'
    }
    '<tr>' + (@($cells) -join '') + '</tr>'
  }
  '<table class="tbl"><thead><tr>' + $head + '</tr></thead><tbody>' + (@($body) -join '') + '</tbody></table>'
}
# narrow: half-width box (KPI cards in two columns); wide: full-width row (a wider graph so its text keeps its size)
function Feature([string]$f, [bool]$narrow = $false, [bool]$wide = $false) {
  switch ($f) {
    'kpi' { Kpis $narrow }
    # A full-width row carries both sizes; the template's CSS shows the one that fits the window, so no script is needed.
    'trend' { Panel $S.trend.title $(if ($wide) { '<div class="chart-w">' + (TrendSvg $true) + '</div><div class="chart-n">' + (TrendSvg) + '</div>' } else { TrendSvg }) }
    'departments' { Panel $S.departments.title (DeptBars) }
    'table' { Panel $S.table.title (DetailTable) }
  }
}
# Features the user typed in themselves: a labelled placeholder panel each, so the request is visible on the page.
function CustomNames { @($S.custom | Where-Object { $_ } | ForEach-Object { [string]$_ }) }
function CustomPanel([string]$name) { Panel $name ('<div class="custom-box">' + (Esc $S.text.customNote) + '</div>') }
# The selected features in order; the two graphs share one row at the place of the first of them.
function FeatureFlow {
  $charts = @($feats | Where-Object { $_ -in 'trend', 'departments' })
  $blocks = @(); $chartsDone = $false
  foreach ($f in $feats) {
    if ($f -notin 'trend', 'departments') { $blocks += Feature $f; continue }
    if ($chartsDone) { continue }
    $chartsDone = $true
    if ($charts.Count -eq 2) {
      $cls = if ($charts[0] -eq 'trend') { 'row two' } else { 'row two rev' }
      $blocks += '<div class="' + $cls + '">' + (Feature $charts[0]) + (Feature $charts[1]) + '</div>'
    } else { $blocks += Feature $f $false $true }
  }
  foreach ($c in CustomNames) { $blocks += CustomPanel $c }
  '<div class="stack">' + ($blocks -join '') + '</div>'
}
function AppHead([string[]]$chips) {
  '<div class="app-head"><strong>' + (Esc $S.title) + '</strong><div class="chips">' + ((@($chips) | ForEach-Object { '<span class="chip">' + (Esc $_) + '</span>' }) -join '') + '</div></div>'
}
function Layout([string]$d) {
  switch ($d) {
    'one-screen' { (AppHead @($S.text.periodChip, $S.text.groupChip)) + (FeatureFlow) }
    'tabs' {
      $radios = ''; $labels = ''; $panels = ''
      $custom = @(CustomNames); $n = $feats.Count + $custom.Count
      for ($i = 0; $i -lt $n; $i++) {
        $isCustom = $i -ge $feats.Count
        $tabName = if ($isCustom) { $custom[$i - $feats.Count] } else { $S.tabNames.($feats[$i]) }
        $radios += '<input type="radio" class="tab-radio r' + $i + '" name="gscode-tabs" id="gscode-tab-' + $i + '"' + $(if ($i -eq 0) { ' checked' } else { '' }) + '>'
        $labels += '<label class="l' + $i + '" for="gscode-tab-' + $i + '">' + (Esc $tabName) + '</label>'
        $panels += '<div class="tabpanel p' + $i + '">' + $(if ($isCustom) { CustomPanel $tabName } else { Feature $feats[$i] $false $true }) + '</div>'
      }
      $hint = if ($n -gt 1) { '<p class="tab-hint">' + (Esc $S.text.tabHint) + '</p>' } else { '' }
      (AppHead @($S.text.periodChip)) + $radios + '<div class="tabbar">' + $labels + '</div>' + $hint + '<div class="tabpanels">' + $panels + '</div>'
    }
    'analysis' {
      $groups = @($S.departments.names | Select-Object -First 4)
      $opts = for ($i = 0; $i -lt $groups.Count; $i++) {
        if ($i -lt 3) { '<span class="opt"><span class="box on">&#10003;</span>' + (Esc $groups[$i]) + '</span>' } else { '<span class="opt"><span class="box"></span>' + (Esc $groups[$i]) + '</span>' }
      }
      $metrics = @($S.metrics | Select-Object -First 3)
      $mopts = for ($i = 0; $i -lt $metrics.Count; $i++) { '<span class="opt"><span class="box round' + $(if ($i -eq 0) { ' on' } else { '' }) + '"></span>' + (Esc $metrics[$i]) + '</span>' }
      $side = '<div class="card side"><h4>' + (Esc $S.text.filters) + '</h4><h5>' + (Esc $S.text.periodLabel) + '</h5><div class="field">' + (Esc $S.text.periodValue) + '</div>' +
        '<h5>' + (Esc $S.text.groupLabel) + '</h5>' + (@($opts) -join '') + '<h5>' + (Esc $S.text.metricLabel) + '</h5>' + (@($mopts) -join '') +
        '<div class="btn">' + (Esc $S.text.apply) + '</div></div>'
      (AppHead @($S.text.exportChip)) + '<div class="split">' + $side + '<div>' + (FeatureFlow) + '</div></div>'
    }
  }
}
function Candidate([string]$d, [string]$label) {
  '<section class="cand"><div class="cand-head"><b>' + (Esc $label) + '</b><span>' + (Esc $S.layouts.$d.desc) + '</span></div><div class="frame">' + (Layout $d) + '</div></section>'
}

# ---------- page ----------
$caption = switch ($stageV) { 'features' { $S.text.stageFeatures } 'design' { $S.text.stageDesign } 'final' { $S.text.stageFinal } }
if ($stageV -eq 'final' -and $designV -eq 'multi-view') { $caption = $S.text.stageMultiView }
$revText = ([string]$S.text.revision).Replace('{n}', [string]$rev).Replace('{time}', $time)
$pageHint = if ($stageV -eq 'final') { $S.text.reviewInChat } else { $S.text.chooseInChat }
$body = '<div class="pv-head"><div><span class="badge">' + (Esc $S.text.badge) + '</span><h1>' + (Esc $S.title) + '</h1><p>' + (Esc $caption) + '</p><p class="hint">' + (Esc $pageHint) + '</p></div><span class="pv-rev">' + (Esc $revText) + '</span></div>'
if ($noteV) { $body += '<p class="note">' + (Esc $S.text.changeRequest) + (Esc $noteV) + '</p>' }
switch ($stageV) {
  'features' { $body += '<div class="gallery">' + ((@($feats) | ForEach-Object { '<div><h3>' + (Esc $S.featureNames.$_) + '</h3>' + (Feature $_ $true) + '</div>' }) -join '') + '</div>' }
  { $_ -eq 'design' -or ($_ -eq 'final' -and $designV -eq 'multi-view') } {
    # In design these radios compare candidates; in final they demonstrate the selected app navigation.
    $isAppViews = $stageV -eq 'final'
    $shown = if ($isAppViews) { @($views) } else { @($AllDesigns) + @('all') }
    $active = if ($isAppViews) { $views[0] } elseif ($compareV -eq 'all') { 'all' } elseif ($designV -in $AllDesigns) { $designV } else { $AllDesigns[0] }
    $radios = ''; $labels = ''; $panels = ''
    foreach ($d in $shown) {
      $label = if ($d -eq 'all') { $S.text.compareAll } else { $S.layouts.$d.name }
      $radios += '<input class="design-radio" type="radio" name="gscode-compare" id="gscode-compare-' + $d + '" value="' + $d + '"' + $(if ($d -eq $active) { ' checked' } else { '' }) + '>'
      $labels += '<label id="gscode-compare-label-' + $d + '" for="gscode-compare-' + $d + '">' + (Esc $label) + '</label>'
      if ($d -ne 'all') { $panels += '<div class="design-panel" data-design="' + $d + '" role="region" aria-labelledby="gscode-compare-label-' + $d + '">' + (Candidate $d $S.layouts.$d.name) + '</div>' }
    }
    $purpose = if ($isAppViews) { 'app-navigation' } else { 'design-comparison' }
    $legend = if ($isAppViews) { $S.text.appViewsLabel } else { $S.text.compareLabel }
    $hint = if ($isAppViews) { $S.text.appViewsHint } else { $S.text.compareHint }
    $body += '<fieldset class="design-compare" data-purpose="' + $purpose + '"><legend>' + (Esc $legend) + '</legend>' + $radios + '<div class="design-switch">' + $labels + '</div><p class="compare-hint">' + (Esc $hint) + '</p><div class="design-panels">' + $panels + '</div></fieldset>'
  }
  'final' { if ($designV -ne 'multi-view') { $body += Candidate $designV (([string]$S.text.chosenPrefix) + $S.layouts.$designV.name) } }
}
$body += '<p class="sample">' + (Esc $S.sampleNote) + '</p>'

$state = [ordered]@{ version = 1; revision = $rev; updatedAt = $time; stage = $stageV; features = @($feats); design = $designV; designViews = @($views); comparison = $compareV; note = $noteV; spec = $S }
$stateJson = (ConvertTo-Json -InputObject $state -Depth 12 -Compress).Replace('<', '\u003c').Replace('>', '\u003e').Replace('&', '\u0026')
$theme = [IO.File]::ReadAllText((Join-Path $assets 'preview-theme.css'), $Utf8)
$slots = @{ TITLE = (Esc $S.title); THEME = $theme; BODY = $body; STATE = $stateJson }
$template = [IO.File]::ReadAllText((Join-Path $assets 'preview-template.html'), $Utf8)
$html = [regex]::Replace($template, '\{\{(TITLE|THEME|BODY|STATE)\}\}', [Text.RegularExpressions.MatchEvaluator] { param($m) $slots[$m.Groups[1].Value] })

if ($created) {
  $parent = if ($OutDir) { $OutDir } else { [IO.Path]::GetTempPath() }
  if (-not (Test-Path -LiteralPath $parent -PathType Container)) { Fail 'output parent directory not found' }
  $dir = Join-Path $parent ($Prefix + [Guid]::NewGuid().ToString('N').Substring(0, 12))
  New-Item -ItemType Directory -Path $dir | Out-Null
  $path = Join-Path $dir $PageName
}
$tmp = $path + '.tmp'
[IO.File]::WriteAllText($tmp, $html, $Utf8)
Move-Item -LiteralPath $tmp -Destination $path -Force
Out-Json ([ordered]@{ path = $path; url = ([Uri]$path).AbsoluteUri; dir = (Split-Path -Parent $path); created = $created; revision = $rev; stage = $stageV; features = @($feats); design = $designV })
