# Windows PowerShell 5.1+; no dependency, no network. Static desktop preview styled after the GSC X design (template frontend/src/components/x/DESIGN.md).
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
# GSC X 모양을 흉내 낸 조각: 조회 조건(x-filter-box), 목록 위 버튼 바(x-action-bar), 표(x-table), 입력 폼(x-form), 하단 버튼(x-footer).
# 한 기능 카드 안에서 solid primary 버튼은 하나만 둔다.
$refreshIcon='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/><path d="M3 3v5h5"/><path d="M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"/><path d="M16 16h5v5"/></svg>'
$saveNote='onclick="this.closest(''section'').querySelector(''.feedback'').textContent=''미리보기에서 입력을 확인했어요. 실제 저장되지는 않아요.''"'
$approveNote='onclick="this.closest(''section'').querySelector(''.feedback'').textContent=''승인 화면의 작동 예시입니다 (저장 안 됨).''"'
$i=0
foreach ($f in @($d.features)) {
  $name=Esc $f.name; if (-not $name) { continue }
  $desc=Esc $f.description
  $type=if ($f.uiType -in $allowed) { [string]$f.uiType } else { 'other' }
  $content=''
  switch ($type) {
    form { $content='<div class="x-form"><label class="field-label" for="f'+$i+'-title">제목</label><div class="form-field"><input id="f'+$i+'-title" class="x-input" placeholder="제목을 입력하세요"></div><label class="field-label" for="f'+$i+'-body">내용</label><div class="form-field"><textarea id="f'+$i+'-body" class="x-input" rows="3" placeholder="내용을 입력하세요"></textarea></div></div><div class="x-footer"><p class="feedback" aria-live="polite"></p><button type="button" class="x-button solid" '+$saveNote+'>작성하기</button></div>' }
    list { $content='<div class="x-filter-box"><div class="x-filter-item"><label for="f'+$i+'-keyword">검색어</label><input id="f'+$i+'-keyword" class="x-input" placeholder="검색어를 입력하세요"></div><div class="x-filter-actions"><button type="button" class="x-button x-icon-button" aria-label="초기화" title="초기화">'+$refreshIcon+'</button><button type="button" class="x-button solid">조회</button></div></div><div class="x-action-bar"><span class="total">총 <b>3</b></span></div><table class="x-table"><thead><tr><th class="num">No</th><th>항목</th><th>상태</th><th>상세</th></tr></thead><tbody><tr class="list-row"><td class="num">1</td><td>첫 번째 항목</td><td><span class="x-badge primary">진행 중</span></td><td><span class="link">확인하기</span></td></tr><tr class="list-row"><td class="num">2</td><td>두 번째 항목</td><td><span class="x-badge success">완료</span></td><td><span class="link">확인하기</span></td></tr><tr class="list-row"><td class="num">3</td><td>세 번째 항목</td><td><span class="x-badge neutral">대기</span></td><td><span class="link">확인하기</span></td></tr></tbody></table>' }
    detail { $content='<div class="x-form"><span class="field-label">상태</span><div class="form-field"><span class="x-badge primary">진행 중</span></div><span class="field-label">담당</span><div class="form-field">예시 담당자</div></div><p class="muted">항목을 선택하면 자세한 내용을 보여 주는 화면 예시입니다.</p>' }
    approval { $content='<div class="x-form"><span class="field-label">검토 요청</span><div class="form-field"><span class="x-badge warning">대기</span></div></div><div class="x-footer"><p class="feedback" aria-live="polite"></p><button type="button" class="x-button solid" '+$approveNote+'>승인해 보기</button></div>' }
    chart { $content='<div class="bars"><span style="height:45%"></span><span style="height:70%"></span><span style="height:58%"></span><span style="height:88%"></span><span style="height:64%"></span></div><p class="muted">예시 데이터 · 실제 수치가 아닙니다.</p>' }
    cards { $content='<div class="metrics"><div><small>전체</small><strong>128</strong></div><div><small>진행 중</small><strong>36</strong></div><div><small>완료</small><strong>92</strong></div></div>' }
    table { $content='<div class="x-action-bar"><span class="total">총 <b>2</b></span></div><table class="x-table"><thead><tr><th>항목</th><th>상태</th><th>담당</th></tr></thead><tbody><tr><td>예시 A</td><td><span class="x-badge primary">진행</span></td><td>담당자 A</td></tr><tr><td>예시 B</td><td><span class="x-badge success">완료</span></td><td>담당자 B</td></tr></tbody></table>' }
    default { $content='<p class="muted">선택한 기능의 화면 예시입니다. 세부 동작은 최종 기획을 따릅니다.</p>' }
  }
  $items.Add('<section class="feature" data-feature="'+$i+'"><div class="feature-head"><h2>'+$name+'</h2><p>'+$desc+'</p></div>'+$content+'</section>')
  $tabButtons.Add('<button type="button" class="tab" data-target="'+$i+'" onclick="showFeature('+ $i +')">'+$name+'</button>')
  $i++
}
$layoutClass=if ($layout -eq 'stack') {'stack'} elseif ($layout -eq 'tabs') {'tabs-layout'} else {'grid'}
$tabs=if ($layout -eq 'tabs') {'<div class="tabs" role="group" aria-label="업무 화면 선택">'+($tabButtons -join '')+'</div>'} else {''}
# 색·간격·모서리는 preview-theme.css의 --x-* 변수만 쓴다. 버튼 테두리(#0000004d)는 x-button처럼 컴포넌트 안에 둔다.
$css=@'
*,*::before,*::after{box-sizing:border-box}
body{margin:0;font-family:var(--x-font-family);font-size:var(--x-font-size-body);line-height:var(--x-line-height-body);color:var(--x-color-fg-base);background:var(--x-color-bg-page);-webkit-font-smoothing:antialiased}
h1,h2,p{margin:0}
button,input,textarea{font:inherit;color:inherit}
main{max-width:1280px;margin:0 auto;padding:var(--x-spacing-lg-xl)}
.page-head{margin-bottom:var(--x-spacing-lg)}
h1{font-size:20px;line-height:24px;font-weight:600}
.lead{margin-top:var(--x-spacing-xs);color:var(--x-color-fg-secondary)}
.features.grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:var(--x-spacing-lg);align-items:start}
.features.stack{display:grid;gap:var(--x-spacing-lg)}
.features.tabs-layout{display:block}
.feature{min-width:0;display:flex;flex-direction:column;gap:var(--x-spacing-md);background:var(--x-color-bg-base);border-radius:var(--x-radius-lg);padding:var(--x-spacing-lg) var(--x-spacing-lg-xl) var(--x-spacing-lg-xl)}
.tabs-layout .feature{display:none}
.tabs-layout .feature.active{display:flex}
.feature-head{display:grid;gap:var(--x-spacing-2xs)}
.feature-head h2{font-size:18px;line-height:28px;font-weight:700}
.feature-head p,.muted{color:var(--x-color-fg-tertiary)}
.tabs{display:flex;gap:var(--x-spacing-xs);margin-bottom:var(--x-spacing-lg);border-bottom:var(--x-border-width-md) solid var(--x-color-border-divider)}
.tab{height:34px;padding:0 var(--x-spacing-md);margin-bottom:calc(var(--x-border-width-md) * -1);border:0;border-bottom:var(--x-border-width-lg) solid transparent;background:transparent;color:var(--x-color-fg-secondary);font-weight:500;cursor:pointer}
.tab:hover{color:var(--x-color-fg-base)}
.tab.active{color:var(--x-color-fg-primary);border-bottom-color:var(--x-color-border-primary);font-weight:600}
.x-button{--x-button-fg:var(--x-color-fg-neutral-bold);--x-button-bg:var(--x-color-bg-base);--x-button-border:#0000004d;display:inline-flex;flex:none;align-items:center;justify-content:center;gap:var(--x-spacing-xs);height:var(--x-size-base-sm-md);padding:0 var(--x-spacing-md);border:var(--x-border-width-control) solid var(--x-button-border);border-radius:var(--x-radius-sm);background:var(--x-button-bg);color:var(--x-button-fg);font-size:13px;font-weight:600;line-height:20px;white-space:nowrap;cursor:pointer}
.x-button:hover{--x-button-bg:var(--x-color-bg-neutral-tint)}
.x-button.solid{--x-button-bg:var(--x-color-bg-primary);--x-button-fg:var(--x-color-fg-primary-invert);--x-button-border:transparent;padding:0 var(--x-spacing-lg-xl)}
.x-button.solid:hover{--x-button-bg:var(--x-color-bg-primary-hover)}
.x-button.solid:active{--x-button-bg:var(--x-color-bg-primary-active)}
.x-icon-button{width:var(--x-size-base-sm-md);padding:0}
.x-icon-button svg{width:var(--x-size-icon-sm);height:var(--x-size-icon-sm)}
.x-input{display:block;width:100%;min-width:0;height:var(--x-size-base-sm-md);padding:0 var(--x-spacing-sm);border:0;border-radius:var(--x-radius-sm);background:var(--x-color-bg-base);box-shadow:inset 0 0 0 var(--x-border-width-md) var(--x-color-border-base);outline:none}
textarea.x-input{height:auto;min-height:60px;padding:var(--x-spacing-xs) var(--x-spacing-sm);resize:vertical}
.x-input:hover{box-shadow:inset 0 0 0 var(--x-border-width-md) var(--x-color-border-hover)}
.x-input:focus{box-shadow:inset 0 0 0 var(--x-border-width-md) var(--x-color-border-primary),0 0 0 3px var(--x-color-effect-focus-primary)}
.x-input::placeholder{color:var(--x-color-fg-hint)}
.x-filter-box{display:flex;align-items:center;gap:var(--x-spacing-md);padding:var(--x-spacing-md) var(--x-spacing-lg);border-radius:var(--x-radius-lg);background:var(--x-color-bg-primary-tint)}
.x-filter-item{display:flex;flex:1;align-items:center;gap:var(--x-spacing-sm);min-width:0;max-width:360px}
.x-filter-item label{flex:none;color:var(--x-color-fg-secondary);font-size:13px;font-weight:500;line-height:18px}
.x-filter-actions{display:flex;gap:var(--x-spacing-xs);margin-left:auto}
.x-action-bar{display:flex;align-items:center;justify-content:space-between;min-height:var(--x-size-base-sm-md)}
.x-action-bar .total{font-weight:500}
.x-action-bar .total b{color:var(--x-color-fg-primary);font-weight:600}
.x-table{width:100%;border-collapse:collapse;border-top:var(--x-border-width-lg) solid var(--x-color-border-primary);font-size:13px;line-height:20px}
.x-table th,.x-table td{height:35px;padding:0 var(--x-spacing-sm);text-align:left;border-bottom:var(--x-border-width-md) solid var(--x-color-border-base)}
.x-table th{background:var(--x-color-bg-tertiary);font-weight:500}
.x-table .num{width:48px;text-align:center;color:var(--x-color-fg-secondary)}
.x-table .link{color:var(--x-color-fg-link);text-decoration:underline;text-underline-offset:2px}
.x-badge{display:inline-flex;align-items:center;height:var(--x-size-base-sm-md);padding:var(--x-spacing-xs) 10px;border-radius:var(--x-radius-full);font-size:13px;font-weight:600;line-height:20px;white-space:nowrap}
.x-badge.primary{background:var(--x-color-bg-primary-tint);color:var(--x-color-fg-primary-bold)}
.x-badge.success{background:var(--x-color-badge-success-bg);color:var(--x-color-badge-success-fg)}
.x-badge.warning{background:var(--x-color-badge-warning-bg);color:var(--x-color-badge-warning-fg)}
.x-badge.neutral{background:var(--x-color-badge-neutral-bg);color:var(--x-color-badge-neutral-fg)}
.x-form{display:grid;grid-template-columns:120px minmax(0,1fr);border-top:var(--x-border-width-control) solid var(--x-color-border-primary)}
.x-form .field-label,.x-form .form-field{display:flex;align-items:center;min-height:36px;border-bottom:var(--x-border-width-md) solid var(--x-color-border-base)}
.x-form .field-label{padding:var(--x-spacing-xs) var(--x-spacing-sm) var(--x-spacing-xs) var(--x-spacing-lg);background:var(--x-color-bg-secondary);color:var(--x-color-fg-secondary);font-size:14px;font-weight:500;line-height:20px}
.x-form .form-field{padding:var(--x-spacing-xs) var(--x-spacing-sm)}
.x-footer{display:flex;align-items:center;justify-content:flex-end;gap:var(--x-spacing-sm)}
.feedback{flex:1;color:var(--x-color-fg-tertiary);text-align:right}
.bars{display:flex;align-items:flex-end;gap:var(--x-spacing-xl);height:160px;padding:0 var(--x-spacing-xl);border-bottom:var(--x-border-width-md) solid var(--x-color-border-divider)}
.bars span{flex:1;background:var(--q-chart-color-1);border-radius:var(--x-radius-xs) var(--x-radius-xs) 0 0}
.metrics{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:var(--x-spacing-sm)}
.metrics div{display:grid;gap:var(--x-spacing-xs);padding:var(--x-spacing-lg) var(--x-spacing-lg-xl);border:var(--x-border-width-control) solid var(--x-color-border-secondary);border-radius:var(--x-radius-lg)}
.metrics small{font-size:13px;color:var(--x-color-fg-secondary)}
.metrics strong{font-size:20px;line-height:24px;font-weight:600}
.foot{margin-top:var(--x-spacing-lg);color:var(--x-color-fg-tertiary)}
button:focus-visible{outline:none;box-shadow:0 0 0 3px var(--x-color-effect-focus-primary)}
@media (max-width:760px){.features.grid{grid-template-columns:1fr}.x-filter-box{flex-wrap:wrap}.x-filter-item{max-width:none}}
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
$css=$fontCss+"`n"+$theme+"`n"+$css
$js=@'
function showFeature(n){document.querySelectorAll('.feature').forEach((x,i)=>x.classList.toggle('active',i===n));document.querySelectorAll('.tab').forEach((x,i)=>x.classList.toggle('active',i===n));}if(document.querySelector('.tabs-layout'))showFeature(0);
'@
# 서비스 본문만 그린다. 상단 내비게이션 바·사이드 메뉴·플랫폼 헤더·로고·계정 메뉴는 넣지 않는다.
$html='<!doctype html><html lang="ko" data-color-theme="jade-green"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>'+(Esc $d.title)+'</title><style>'+$css+'</style></head><body><main><div class="page-head"><h1>'+(Esc $d.title)+'</h1><p class="lead">선택한 기능으로 만든 PC 화면 예시입니다. 앱 공통 상단 헤더는 GSCode 플랫폼이 제공합니다.</p></div>'+$tabs+'<div class="features '+$layoutClass+'">'+($items -join '')+'</div><p class="foot">이 화면은 샘플입니다. 버튼·입력은 미리보기에서만 동작하며 실제 데이터는 저장하지 않습니다. 디자인 변경은 대화에서 요청해 주세요.</p></main><script>'+$js+'</script></body></html>'
WriteUtf $path $html
$url=([uri]$path).AbsoluteUri
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
[Console]::Out.WriteLine((ConvertTo-Json @{path=$path;url=$url;created=$created;layout=$layout;featureCount=$i} -Compress))
