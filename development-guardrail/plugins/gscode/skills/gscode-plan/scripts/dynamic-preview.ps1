# Windows PowerShell 5.1+; no dependency, no network. Static desktop preview with shadcn-vue-inspired styling.
param([string]$Spec = '', [string]$Preview = '', [string]$OutDir = '', [string]$Cleanup = '')
$ErrorActionPreference = 'Stop'
$utf = New-Object System.Text.UTF8Encoding($false)
function Fail($m) { throw $m }
function Esc($s) { [System.Net.WebUtility]::HtmlEncode([string]$s) }
function WriteUtf($p,$v) { [IO.File]::WriteAllText($p,$v,$utf) }
$prefix='gscode-preview-'; $page='preview.html'
if ($Cleanup) {
  $dir=if ([IO.Path]::GetFileName($Cleanup) -eq $page) { Split-Path -Parent $Cleanup } else { $Cleanup }
  if (-not (Test-Path -LiteralPath $dir -PathType Container)) { return }
  $item=Get-Item -LiteralPath $dir
  if (-not $item.Name.StartsWith($prefix) -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { Fail 'unsafe preview cleanup path' }
  foreach ($c in @(Get-ChildItem -LiteralPath $dir -Force)) { if ($c.PSIsContainer -or $c.Name -ne $page) { Fail 'unexpected preview file' } }
  Remove-Item -LiteralPath $dir -Recurse -Force
  return
}
if (-not $Spec -or -not (Test-Path -LiteralPath $Spec -PathType Leaf)) { Fail 'UTF-8 JSON -Spec is required' }
$d=[IO.File]::ReadAllText((Resolve-Path -LiteralPath $Spec).Path,$utf) | ConvertFrom-Json
if (-not $d.title -or -not $d.features -or @($d.features).Count -eq 0) { Fail 'spec needs title and features' }
$allowed=@('form','list','detail','approval','chart','cards','table','other')
if ($Preview) {
  $target=Get-Item -LiteralPath $Preview -ErrorAction Stop
  if ($target.Name -ne $page -or -not $target.Directory.Name.StartsWith($prefix) -or ($target.Attributes -band [IO.FileAttributes]::ReparsePoint)) { Fail 'not a GSCode preview page' }
  $path=$target.FullName; $created=$false
} else {
  $base=if ($OutDir) { $OutDir } else { [IO.Path]::GetTempPath() }
  if (-not (Test-Path -LiteralPath $base -PathType Container)) { Fail 'output folder not found' }
  $dir=Join-Path $base ($prefix+[guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $dir | Out-Null
  $path=Join-Path $dir $page; $created=$true
}
$layout=if ($d.layout -in @('stack','grid','tabs')) { [string]$d.layout } else { 'grid' }
$items=New-Object System.Collections.Generic.List[string]
$tabButtons=New-Object System.Collections.Generic.List[string]
$i=0
foreach ($f in @($d.features)) {
  $name=Esc $f.name; if (-not $name) { continue }
  $desc=Esc $f.description
  $type=if ($f.uiType -in $allowed) { [string]$f.uiType } else { 'other' }
  $content=''
  switch ($type) {
    form { $content='<label class="field-label">제목<input placeholder="제목을 입력하세요"></label><label class="field-label">내용<textarea rows="3" placeholder="내용을 입력하세요"></textarea></label><button type="button" class="btn" onclick="this.closest(''section'').querySelector(''.feedback'').textContent=''미리보기에서 입력을 확인했어요. 실제 저장되지는 않아요.''">작성하기</button><p class="feedback" aria-live="polite"></p>' }
    list { $content='<div class="list-row">첫 번째 항목 <span>확인하기</span></div><div class="list-row">두 번째 항목 <span>확인하기</span></div><div class="list-row">세 번째 항목 <span>확인하기</span></div>' }
    detail { $content='<div class="list-row">상태 <strong>진행 중</strong></div><div class="list-row">담당 <strong>예시 담당자</strong></div><p class="muted">항목을 선택하면 자세한 내용을 보여 주는 화면 예시입니다.</p>' }
    approval { $content='<div class="list-row">검토 요청 <strong>대기</strong></div><button type="button" class="btn" onclick="this.nextElementSibling.textContent=''승인 화면의 작동 예시입니다 (저장 안 됨).''">승인해 보기</button><p class="feedback" aria-live="polite"></p>' }
    chart { $content='<div class="bars"><span style="height:45%"></span><span style="height:70%"></span><span style="height:58%"></span><span style="height:88%"></span><span style="height:64%"></span></div><p class="muted">예시 데이터 · 실제 수치가 아닙니다.</p>' }
    cards { $content='<div class="metrics"><div><small>전체</small><strong>128</strong></div><div><small>진행 중</small><strong>36</strong></div><div><small>완료</small><strong>92</strong></div></div>' }
    table { $content='<table><thead><tr><th>항목</th><th>상태</th><th>담당</th></tr></thead><tbody><tr><td>예시 A</td><td>진행</td><td>담당자 A</td></tr><tr><td>예시 B</td><td>완료</td><td>담당자 B</td></tr></tbody></table>' }
    default { $content='<p class="muted">선택한 기능의 화면 예시입니다. 세부 동작은 최종 기획을 따릅니다.</p>' }
  }
  $items.Add('<section class="feature" data-feature="'+$i+'"><div class="feature-head"><h2>'+$name+'</h2><p>'+$desc+'</p></div>'+$content+'</section>')
  $tabButtons.Add('<button type="button" class="tab" data-target="'+$i+'" onclick="showFeature('+ $i +')">'+$name+'</button>')
  $i++
}
$layoutClass=if ($layout -eq 'stack') {'stack'} elseif ($layout -eq 'tabs') {'tabs-layout'} else {'grid'}
$tabs=if ($layout -eq 'tabs') {'<div class="tabs" role="group" aria-label="업무 화면 선택">'+($tabButtons -join '')+'</div>'} else {''}
$css=@'
:root{font-family:'Pretendard Variable',sans-serif;color:var(--foreground);background:var(--background);font-synthesis:none}*{box-sizing:border-box}body{margin:0}main{max-width:1150px;margin:0 auto;padding:32px 28px}h1{font-size:26px;margin:0 0 10px;letter-spacing:-.03em}.lead{font-size:15px;color:var(--muted-foreground);margin:0 0 24px}h2{font-size:17px;margin:0 0 6px}.feature-head p{font-size:13px;color:var(--muted-foreground);margin:0 0 18px}.features.grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:18px}.features.stack{display:grid;gap:18px}.features.tabs-layout{display:block}.feature{min-width:0;background:var(--card);border:1px solid var(--border);border-radius:8px;padding:22px;box-shadow:0 1px 2px #0000000d}.tabs-layout .feature{display:none}.tabs-layout .feature.active{display:block}.tabs{display:flex;gap:8px;border-bottom:1px solid var(--border);margin:0 0 18px;padding-bottom:10px}.tab{background:transparent;border:0;border-radius:7px;padding:9px 12px;cursor:pointer;color:var(--muted-foreground)}.tab.active{background:var(--brand-soft);color:var(--foreground);font-weight:700}.btn{background:var(--primary);border:1px solid var(--primary);border-radius:7px;color:var(--primary-foreground);font-size:13px;padding:9px 15px;cursor:pointer}.btn:hover{background:var(--primary)}.field-label{display:block;font-size:13px;font-weight:600;margin:12px 0}.field-label input,.field-label textarea{width:100%;border:1px solid var(--input);border-radius:7px;display:block;padding:10px;margin-top:7px;font:inherit;font-weight:400}.field-label textarea{resize:vertical}.feedback,.muted{color:var(--muted-foreground);font-size:13px}.list-row{display:flex;justify-content:space-between;padding:13px 2px;border-bottom:1px solid var(--border);font-size:15px}.list-row span{color:var(--muted-foreground)}.metrics{display:flex;gap:10px}.metrics div{background:var(--background);border:1px solid var(--border);padding:14px;border-radius:8px;flex:1;display:grid;gap:9px}.metrics small{color:var(--muted-foreground)}.metrics strong{font-size:26px}.bars{display:flex;height:160px;gap:24px;align-items:end;border-bottom:1px solid var(--border);padding:0 24px}.bars span{background:var(--chart-1);border-radius:4px 4px 0 0;flex:1}table{width:100%;border-collapse:collapse;font-size:13px}th,td{padding:12px;text-align:left;border-bottom:1px solid var(--border)}th{color:var(--muted-foreground);background:var(--background)}.foot{margin-top:25px;color:var(--muted-foreground);font-size:13px}button:focus-visible,input:focus-visible,textarea:focus-visible{outline:2px solid var(--ring);outline-offset:2px}
'@
# 내장 Pretendard를 HTML에 포함해 네트워크 없이 같은 폰트로 시안을 확인한다.
$assets=Join-Path $PSScriptRoot '../assets'
$theme=[IO.File]::ReadAllText((Join-Path $assets 'preview-theme.css'),$utf)
$fontDir=Join-Path $assets 'selection-ui/assets'
$fontCssFile=Get-ChildItem -LiteralPath $fontDir -Filter '*.css' | Select-Object -First 1
$fontSource=[IO.File]::ReadAllText($fontCssFile.FullName,$utf)
$fontCss=([regex]::Matches($fontSource,'@font-face\{[^}]+\}') | ForEach-Object { $_.Value }) -join "`n"
$fontCss=[regex]::Replace($fontCss,'url\(([^)]+)\)', {
  param($match)
  $fontName=$match.Groups[1].Value.Trim('"',"'").TrimStart('./')
  $fontBytes=[IO.File]::ReadAllBytes((Join-Path $fontDir $fontName))
  'url(data:font/woff2;base64,'+[Convert]::ToBase64String($fontBytes)+')'
})
$css=$fontCss+"`n"+$theme+"`n"+$css+"`n:root{font-size:15px;line-height:1.6}button,input,textarea{font:inherit}.tab.active{color:var(--brand-foreground)}"
$js=@'
function showFeature(n){document.querySelectorAll('.feature').forEach((x,i)=>x.classList.toggle('active',i===n));document.querySelectorAll('.tab').forEach((x,i)=>x.classList.toggle('active',i===n));}if(document.querySelector('.tabs-layout'))showFeature(0);
'@
$html='<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>'+(Esc $d.title)+'</title><style>'+$css+'</style></head><body><main><h1>'+(Esc $d.title)+'</h1><p class="lead">선택한 기능으로 만든 PC 화면 예시입니다. 앱 공통 상단 헤더는 GSCode 플랫폼이 제공합니다.</p>'+$tabs+'<div class="features '+$layoutClass+'">'+($items -join '')+'</div><p class="foot">이 화면은 샘플입니다. 버튼·입력은 미리보기에서만 동작하며 실제 데이터는 저장하지 않습니다. 디자인 변경은 대화에서 요청해 주세요.</p></main><script>'+$js+'</script></body></html>'
WriteUtf $path $html
$url=([uri]$path).AbsoluteUri
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
[Console]::Out.WriteLine((ConvertTo-Json @{path=$path;url=$url;created=$created;layout=$layout;featureCount=$i} -Compress))
