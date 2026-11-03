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

// 입력에서 HTML로 전달되는 내용을 확인한다. 입력 JSON 자체를 사용자 요구의 정답으로 판정하지 않는다.
// 업무 이름 대신 화면 유형·개수·배치를 바꿔 같은 렌더링 계약을 확인한다.
const uiTypes = ['form', 'list', 'detail', 'approval', 'chart', 'cards', 'table', 'other']
function makeSpec(prefix, layout, types) {
  return {
    title: `${prefix} 앱 시안`,
    layout,
    features: types.map((uiType, index) => ({
      id: `${prefix}-${index + 1}`, name: `${prefix} 기능 ${index + 1}`,
      description: `${prefix}에서 요청한 기능 ${index + 1}의 설명입니다.`, uiType,
    })),
  }
}
const cases = [
  { name: '전체 화면 유형·격자 배치', spec: makeSpec('all-types', 'grid', uiTypes) },
  { name: '단일 입력 기능·세로 배치', spec: makeSpec('single-input', 'stack', ['form']) },
  { name: '서로 다른 세 기능·탭 배치', spec: makeSpec('mixed', 'tabs', ['table', 'other', 'detail']) },
]
const spec = cases[0].spec
if (process.env.GSCODE_PREVIEW_TEST_SPEC) {
  const optionsPath = path.resolve(process.env.GSCODE_PREVIEW_TEST_SPEC)
  const specContents = readFileSync(optionsPath, 'utf8')
  const appSpec = JSON.parse(specContents.replace(/^\uFEFF/, ''))
  assert.ok(typeof appSpec.title === 'string' && appSpec.title.length, '앱 시안에는 title이 필요합니다.')
  assert.ok(Array.isArray(appSpec.features) && appSpec.features.length, '앱 시안에는 비어 있지 않은 features 배열이 필요합니다.')
  for (const feature of appSpec.features) {
    assert.ok(typeof feature.name === 'string' && feature.name.length, '기능에는 name이 필요합니다.')
    assert.equal(typeof feature.description, 'string', '기능에는 description이 필요합니다.')
  }
  cases.push({ name: '지정한 앱의 기능', spec: appSpec, specPath: optionsPath, specContents })
}

function assertPreview(result, input) {
  const dom = open(result)
  const doc = dom.window.document
  // HTML 파서의 표준 줄바꿈 정규화는 내용 변경으로 취급하지 않는다.
  const text = value => value.replace(/\r\n?/g, '\n')
  const layout = ['grid', 'stack', 'tabs'].includes(input.layout) ? input.layout : 'grid'
  assert.equal(result.layout, layout)
  assert.equal(result.featureCount, input.features.length)
  assert.equal(doc.querySelector('title').textContent, text(input.title))
  assert.equal(doc.querySelector('h1').textContent, text(input.title))
  const features = [...doc.querySelectorAll('.feature')]
  assert.deepEqual(features.map(feature => feature.querySelector('h2').textContent), input.features.map(feature => text(feature.name)))
  assert.deepEqual(features.map(feature => feature.querySelector('.feature-head p').textContent), input.features.map(feature => text(feature.description)))
  assert.ok(doc.querySelector(`.features.${layout === 'tabs' ? 'tabs-layout' : layout}`))
  assert.equal(Boolean(doc.querySelector('.tabs')), layout === 'tabs')
  if (layout === 'tabs') {
    assert.deepEqual([...doc.querySelectorAll('.tab')].map(tab => tab.textContent), input.features.map(feature => text(feature.name)))
  }
  const selectors = {
    form: '.x-form input', list: '.x-filter-box', detail: '.x-form',
    approval: '.x-footer .x-button', chart: '.bars', cards: '.metrics',
    table: '.x-table', other: '.muted',
  }
  for (const [index, feature] of input.features.entries()) {
    const type = uiTypes.includes(feature.uiType) ? feature.uiType : 'other'
    assert.ok(features[index].querySelector(selectors[type]), `${feature.name}: ${type} 화면 유형`)
    if (type === 'form' || type === 'detail') assert.ok(features[index].querySelector('.field-label'))
    if (type === 'list') {
      assert.ok(features[index].querySelector('.list-row'))
      assert.ok(features[index].querySelector('.x-action-bar + .x-table'))
    }
    assert.ok(features[index].querySelectorAll('.x-button.solid').length <= 1)
  }
  for (const [type, selector] of [['chart', '.bars'], ['cards', '.metrics'], ['list', '.x-filter-box']]) {
    if (!input.features.some(feature => feature.uiType === type)) assert.equal(doc.querySelector(selector), null, `요청하지 않은 ${type} 화면을 추가하지 않음`)
  }
  if (!input.features.some(feature => ['list', 'table'].includes(feature.uiType))) assert.equal(doc.querySelector('table'), null, '요청하지 않은 표를 추가하지 않음')
  assert.equal(doc.querySelector('nav, aside, header'), null, '서비스 본문만 그림')
  assert.match(doc.querySelector('.lead').textContent, /PC 화면/)
  assert.match(doc.querySelector('.foot').textContent, /실제 데이터는 저장하지 않습니다/)
  return dom
}

for (const [index, scenario] of cases.entries()) {
  test(`${scenario.name}: 받은 기능·설명·순서·화면 유형으로 시안을 만든다`, () => {
    const result = render('-Spec', scenario.specPath ?? writeSpec(`preview-${index}.json`, scenario.spec), '-OutDir', fixtures)
    assert.equal(result.created, true)
    const dom = assertPreview(result, scenario.spec)
    if (scenario.specPath) assert.equal(readFileSync(scenario.specPath, 'utf8'), scenario.specContents, '지정한 앱의 원본 시안 파일을 바꾸지 않음')
    dom.window.close()
  })
}

test('같은 입력·미리보기 파일에 다른 앱 기능을 넣었다 되돌려도 이전 구성은 남지 않는다', () => {
  const specPath = writeSpec('update.json', cases[0].spec)
  const first = render('-Spec', specPath, '-OutDir', fixtures)
  for (const scenario of [...cases.slice(1), cases[0]]) {
    writeFileSync(specPath, JSON.stringify(scenario.spec), 'utf8')
    const updated = render('-Spec', specPath, '-Preview', first.path)
    assert.equal(updated.path, first.path)
    assert.equal(updated.created, false)
    const dom = assertPreview(updated, scenario.spec)
    dom.window.close()
  }
})

test('화면 유형이 없거나 지원하지 않는 값이면 업무 기능을 추측하지 않고 일반 설명을 표시한다', () => {
  const input = makeSpec('unrecognized', 'unknown-layout', ['unknown-type', undefined])
  const result = render('-Spec', writeSpec('fallback.json', input), '-OutDir', fixtures)
  const dom = assertPreview(result, input)
  assert.equal(dom.window.document.querySelector('input, table, .x-footer'), null)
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
  assert.equal(doc.querySelector('.feature-head p').textContent, unsafe.features[0].description)
  dom.window.close()
})

test('정리 요청은 해당 GSCode 미리보기 폴더만 제거한다', () => {
  const sibling = writeSpec('keep-this.json', { note: '다른 파일은 보존한다' })
  const result = render('-Spec', writeSpec('cleanup.json', spec), '-OutDir', fixtures)
  const dir = path.dirname(result.path)
  assert.equal(existsSync(result.path), true)
  execFileSync(powershell, [
    '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass',
    '-File', script, '-Cleanup', result.path,
  ], { encoding: 'utf8', windowsHide: true, timeout: 20000 })
  assert.equal(existsSync(dir), false)
  assert.equal(existsSync(sibling), true)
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
