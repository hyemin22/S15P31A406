import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const require = createRequire(new URL('../../../deployment/frontend/package.json', import.meta.url))
const { JSDOM } = require('jsdom')
const script = fileURLToPath(new URL('../../plugins/gscode/skills/gscode-plan/scripts/dynamic-preview.ps1', import.meta.url))
const powershell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
const fixtures = mkdtempSync(path.join(tmpdir(), 'gscode-dynamic-preview-tests-'))

function render(...args) {
  const output = execFileSync(powershell, [
    '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass',
    '-File', script, ...args,
  ], { encoding: 'utf8', windowsHide: true, timeout: 20000 })
  return JSON.parse(output.trim())
}

function writeSpec(name, spec) {
  const file = path.join(fixtures, name)
  writeFileSync(file, JSON.stringify(spec), 'utf8')
  return file
}

function open(result) {
  return new JSDOM(readFileSync(result.path, 'utf8'))
}

const spec = {
  title: '업무 게시판',
  layout: 'grid',
  features: [
    { id: 'write', name: '글 작성', description: '새 글을 작성합니다.', uiType: 'form' },
    { id: 'list', name: '글 목록', description: '등록된 글을 확인합니다.', uiType: 'list' },
    { id: 'detail', name: '글 상세', description: '선택한 글의 내용을 봅니다.', uiType: 'detail' },
    { id: 'approval', name: '승인 요청', description: '요청을 검토합니다.', uiType: 'approval' },
    { id: 'chart', name: '추이 차트', description: '기간별 변화를 봅니다.', uiType: 'chart' },
    { id: 'cards', name: '요약 카드', description: '핵심 상태를 요약합니다.', uiType: 'cards' },
    { id: 'table', name: '상세 표', description: '항목별 값을 봅니다.', uiType: 'table' },
  ],
}

test('앱별 기능 uiType으로 한 개의 PC 미리보기를 만든다', () => {
  const result = render('-Spec', writeSpec('preview.json', spec), '-OutDir', fixtures)
  const dom = open(result)
  const doc = dom.window.document

  assert.equal(result.created, true)
  assert.equal(result.layout, 'grid')
  assert.equal(result.featureCount, 7)
  assert.equal(doc.querySelectorAll('.feature').length, 7)
  assert.ok(doc.querySelector('.field-label'))
  assert.ok(doc.querySelector('.list-row'))
  assert.ok(doc.querySelector('.metrics'))
  assert.ok(doc.querySelector('.bars'))
  assert.ok(doc.querySelector('table'))
  assert.equal(doc.querySelector('header'), null, '플랫폼 공통 헤더를 앱 미리보기에 만들지 않음')
  assert.match(doc.querySelector('.lead').textContent, /PC 화면/)
  assert.match(doc.querySelector('.foot').textContent, /실제 데이터는 저장하지 않습니다/)
  dom.window.close()
})

test('같은 미리보기 파일을 다른 레이아웃과 기능으로 갱신한다', () => {
  const first = render('-Spec', writeSpec('update-first.json', spec), '-OutDir', fixtures)
  const updatedSpec = {
    title: '업무 게시판 수정',
    layout: 'tabs',
    features: [
      { id: 'one', name: '요청 목록', description: '요청을 확인합니다.', uiType: 'list' },
      { id: 'two', name: '요청 승인', description: '요청을 승인합니다.', uiType: 'approval' },
    ],
  }
  const updated = render('-Spec', writeSpec('update-second.json', updatedSpec), '-Preview', first.path)
  const dom = open(updated)

  assert.equal(updated.path, first.path)
  assert.equal(updated.created, false)
  assert.equal(updated.layout, 'tabs')
  assert.equal(updated.featureCount, 2)
  assert.equal(dom.window.document.title, '업무 게시판 수정')
  assert.equal(dom.window.document.querySelectorAll('.feature').length, 2)
  assert.ok(dom.window.document.querySelector('.tabs'))
  assert.match(dom.window.document.body.textContent, /요청 승인/)
  dom.window.close()
})

test('제목과 기능 설명의 HTML은 실행되지 않고 텍스트로 보존한다', () => {
  const unsafe = {
    title: '</title><img src=x onerror=alert(1)>',
    features: [{ id: 'unsafe', name: '<b>기능</b>', description: '<script>alert(1)</script>', uiType: 'other' }],
  }
  const result = render('-Spec', writeSpec('unsafe.json', unsafe), '-OutDir', fixtures)
  const dom = open(result)
  const doc = dom.window.document

  assert.equal(doc.querySelector('img'), null)
  assert.equal(doc.querySelectorAll('script').length, 1)
  assert.doesNotMatch(doc.querySelector('script').textContent, /alert\(1\)/)
  assert.equal(doc.querySelector('h1').textContent, unsafe.title)
  assert.equal(doc.querySelector('h2').textContent, unsafe.features[0].name)
  dom.window.close()
})

test('정리 요청은 해당 GSCode 미리보기 폴더만 제거한다', () => {
  const result = render('-Spec', writeSpec('cleanup.json', spec), '-OutDir', fixtures)
  const dir = path.dirname(result.path)
  assert.equal(existsSync(result.path), true)
  execFileSync(powershell, [
    '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass',
    '-File', script, '-Cleanup', result.path,
  ], { encoding: 'utf8', windowsHide: true, timeout: 20000 })
  assert.equal(existsSync(dir), false)
})


test('시안과 두 앱 템플릿이 GSC X 디자인 토큰 및 본문 전용 구성을 유지한다', () => {
  // 줄바꿈(CRLF·LF)은 Git 설정과 HTML 파싱에 따라 달라지므로 비교에서 뺀다.
  const read = (url) => readFileSync(url, 'utf8').replaceAll('\r\n', '\n')
  const tokensUrl = new URL('../../../deployment/frontend/src/components/x/styles/tokens.css', import.meta.url)
  const tokens = read(tokensUrl)
  const theme = read(new URL('../../plugins/gscode/skills/gscode-plan/assets/preview-theme.css', import.meta.url))
  const blocks = (css) => [':root', "[data-color-theme='jade-green']"].map((selector) => {
    const start = css.indexOf(selector + ' {')
    assert.ok(start >= 0, `${selector} 블록이 있어야 함`)
    return css.slice(start, css.indexOf('}', start) + 1)
  })
  const source = blocks(tokens)
  assert.match(source[0], /--x-font-size-body: 13px/)
  assert.match(source[1], /--x-color-bg-primary: #12a3ab/)
  assert.deepEqual(blocks(theme), source)
  assert.doesNotMatch(theme, /\.dark\b/, '다크 모드 토큰을 두지 않음')
  for (const kind of ['frontend', 'fullstack']) {
    const app = `../../templates/${kind}/frontend/src/`
    assert.equal(read(new URL(app + 'components/x/styles/tokens.css', import.meta.url)), tokens, `${kind} 템플릿 tokens.css가 원본과 같아야 함`)
    assert.match(read(new URL(app + 'assets/main.css', import.meta.url)), /@import ['"]\.\.\/components\/x\/styles\/index\.css['"]/)
  }
  const result = render('-Spec', writeSpec('design.json', { ...spec, layout: 'tabs' }), '-OutDir', fixtures)
  const dom = open(result)
  const doc = dom.window.document
  const css = doc.querySelector('style').textContent.replaceAll('\r\n', '\n')
  assert.deepEqual(blocks(css), source)
  assert.equal(doc.documentElement.getAttribute('data-color-theme'), 'jade-green')
  assert.match(css, /background:var\(--x-color-bg-page\)/)
  assert.match(css, /@font-face\{font-family:Pretendard Variable/)
  assert.match(css, /url\(data:font\/woff2;base64,/)
  assert.doesNotMatch(css, /url\(["']?https?:/)
  assert.equal(doc.querySelector('nav, aside, header'), null)
  assert.ok(doc.querySelector('.tabs'))
  assert.ok(doc.querySelector('.x-filter-box .x-button.solid'), '조회 조건 영역에 조회 버튼')
  assert.ok(doc.querySelector('.x-action-bar + .x-table'), '목록은 총 N 버튼 바 + 표')
  for (const feature of doc.querySelectorAll('.feature')) {
    assert.ok(feature.querySelectorAll('.x-button.solid').length <= 1, '한 영역에 solid primary 버튼은 하나')
  }
  dom.window.close()
})
