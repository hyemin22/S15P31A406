
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const require = createRequire(new URL('../../../deployment/frontend/package.json', import.meta.url))
const { JSDOM } = require('jsdom')
const script = fileURLToPath(new URL('../../plugins/gscode/skills/gscode-plan/scripts/preview.ps1', import.meta.url))
const powershell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
const fixtures = mkdtempSync(path.join(tmpdir(), 'gscode-preview-tests-'))
console.log('Preview test fixtures: ' + fixtures)

function render(...args) {
  const output = execFileSync(powershell, [
    '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass',
    '-File', script, ...args,
  ], { encoding: 'utf8', windowsHide: true, timeout: 20000 })
  const result = JSON.parse(output.trim())
  assert.ok(!result.error, result.error)
  return result
}
function create(...args) {
  return render('-Stage', 'design', '-Features', 'trend,kpi', '-OutDir', fixtures, ...args)
}
function open(result) {
  return new JSDOM(readFileSync(result.path, 'utf8'))
}
function visible(dom) {
  return [...dom.window.document.querySelectorAll('[data-design]')]
    .filter(panel => dom.window.getComputedStyle(panel).display !== 'none')
    .map(panel => panel.dataset.design)
}
function state(dom) {
  return JSON.parse(dom.window.document.getElementById('gscode-preview-state').textContent)
}

test('A/B/C 전환과 모두 보기는 실제 생성한 HTML에서 비교 화면만 바꾼다', () => {
  const result = create()
  const dom = open(result)
  const doc = dom.window.document
  assert.deepEqual(visible(dom), ['one-screen'])
  assert.equal(doc.querySelectorAll('[data-design]').length, 3)
  assert.equal(doc.querySelectorAll('.hbars').length, 0, '고르지 않은 부서별 그래프를 추가하지 않음')
  for (const design of ['tabs', 'analysis', 'one-screen', 'all']) {
    doc.querySelector('label[for="gscode-compare-' + design + '"]').click()
    assert.equal(doc.querySelector('input[name="gscode-compare"]:checked').value, design)
    assert.deepEqual(visible(dom), design === 'all' ? ['one-screen', 'tabs', 'analysis'] : [design])
    assert.equal(state(dom).stage, 'design')
    assert.equal(state(dom).design, '', '시안 비교를 기획 선택으로 확정하지 않음')
  }
  assert.equal(doc.querySelectorAll('script:not([type="application/json"])').length, 0)
  assert.equal(doc.querySelectorAll('button[type="submit"]').length, 0)
  assert.equal(doc.querySelector('fieldset legend').textContent, '디자인 시안 비교')
  assert.equal(doc.documentElement.getAttribute('data-color-theme'), 'jade-green')
  assert.match(doc.querySelector('style').textContent, /--x-font-size-body: 13px/, 'GSC X 토큰을 넣음')
  assert.doesNotMatch(doc.documentElement.outerHTML, /\{\{[A-Z_]+\}\}/, '채우지 않은 자리 표시가 없음')
  assert.equal(doc.querySelector('nav, aside, header'), null, '서비스 본문만 그림')
  for (const input of doc.querySelectorAll('input[name="gscode-compare"]')) {
    assert.equal(input.labels.length, 1)
    assert.ok(input.labels[0].textContent.length > 0)
    assert.equal(input.tabIndex, 0)
  }
  dom.window.close()
})

test('정적 스냅샷은 모두 보기로 생성해 세 시안을 처음부터 표시한다', () => {
  const dom = open(create('-CompareMode', 'all'))
  assert.deepEqual(visible(dom), ['one-screen', 'tabs', 'analysis'])
  assert.equal(state(dom).design, '')
  dom.window.close()
})

test('대화에서 디자인을 확정하면 같은 파일에 선택한 시안 하나만 남긴다', () => {
  const first = create()
  const final = render('-Preview', first.path, '-Stage', 'final', '-Design', 'analysis')
  assert.equal(final.path, first.path)
  assert.equal(final.created, false)
  assert.equal(final.revision, first.revision + 1)
  const dom = open(final)
  assert.equal(dom.window.document.querySelector('fieldset.design-compare'), null)
  assert.equal(dom.window.document.querySelectorAll('.cand').length, 1)
  assert.equal(state(dom).design, 'analysis')
  assert.deepEqual(state(dom).features, ['trend', 'kpi'])
  dom.window.close()
})

test('실제 앱에 요청한 여러 화면만 최종 미리보기에서 전환하고 이후 갱신에도 보존한다', () => {
  const first = create()
  const final = render('-Preview', first.path, '-Stage', 'final', '-Design', 'multi-view', '-Layouts', 'one-screen,analysis')
  let dom = open(final)
  assert.equal(final.path, first.path)
  assert.equal(state(dom).stage, 'final')
  assert.equal(state(dom).design, 'multi-view')
  assert.deepEqual(state(dom).designViews, ['one-screen', 'analysis'])
  assert.equal(dom.window.document.querySelector('fieldset').dataset.purpose, 'app-navigation')
  assert.equal(dom.window.document.querySelector('fieldset legend').textContent, '앱 화면 전환')
  assert.match(dom.window.document.querySelector('.pv-head .hint').textContent, /선택한 앱 구성/)
  assert.doesNotMatch(dom.window.document.querySelector('.pv-head .hint').textContent, /비교용/)
  assert.equal(dom.window.document.querySelector('[data-design="tabs"]'), null)
  assert.equal(dom.window.document.querySelector('input[value="all"]'), null)
  assert.deepEqual(visible(dom), ['one-screen'])
  dom.window.document.querySelector('label[for="gscode-compare-analysis"]').click()
  assert.deepEqual(visible(dom), ['analysis'])
  dom.window.close()
  const updated = render('-Preview', final.path, '-Note', '실제 앱에서 A와 C를 전환')
  dom = open(updated)
  assert.deepEqual(state(dom).designViews, ['one-screen', 'analysis'])
  dom.window.close()
  const single = render('-Preview', updated.path, '-Design', 'tabs')
  dom = open(single)
  assert.deepEqual(state(dom).designViews, [])
  assert.equal(dom.window.document.querySelectorAll('.cand').length, 1)
  dom.window.close()
})

test('여러 화면 구성은 선택한 화면 두 개 이상을 명시해야 한다', () => {
  const rejects = (args, expected) => assert.throws(() => render('-Features', 'trend,kpi', '-OutDir', fixtures, ...args), error => {
    assert.match(String(error.stdout), expected)
    return true
  })
  rejects(['-Stage', 'final', '-Design', 'multi-view'], /multi-view needs/)
  rejects(['-Stage', 'final', '-Design', 'multi-view', '-Layouts', 'one-screen'], /multi-view needs/)
  rejects(['-Stage', 'final', '-Design', 'multi-view', '-Layouts', 'one-screen,invalid'], /unknown app layout/)
})

test('기존 미리보기의 비교 설정이 없어도 같은 파일과 기능을 보존해 갱신한다', () => {
  const first = create()
  let html = readFileSync(first.path, 'utf8')
  const dom = new JSDOM(html)
  const oldState = state(dom)
  delete oldState.comparison
  delete oldState.spec.text.compareLabel
  delete oldState.spec.text.compareAll
  delete oldState.spec.text.compareHint
  html = html.replace(
    /<script type="application\/json" id="gscode-preview-state">[\s\S]*?<\/script>/,
    () => '<script type="application/json" id="gscode-preview-state">' + JSON.stringify(oldState) + '</script>',
  )
  dom.window.close()
  writeFileSync(first.path, html)
  const updated = render('-Preview', first.path, '-Stage', 'design')
  assert.equal(updated.path, first.path)
  const updatedDom = open(updated)
  assert.deepEqual(state(updatedDom).features, ['trend', 'kpi'])
  assert.equal(state(updatedDom).design, '')
  assert.equal(updatedDom.window.document.querySelector('label[for="gscode-compare-all"]').textContent, '모두 보기')
  updatedDom.window.close()
})

test('제목과 직접 입력에 HTML이 있어도 화면과 저장 상태에서는 데이터로 보존한다', () => {
  const title = '</script><img src=x onerror=alert(1)>'
  const specFile = path.join(fixtures, 'custom-spec.json')
  writeFileSync(specFile, JSON.stringify({ title, custom: ['<img src=x>'] }))
  const dom = open(create('-Spec', specFile))
  assert.equal(dom.window.document.querySelector('h1').textContent, title)
  assert.equal(dom.window.document.querySelector('img'), null)
  assert.equal(state(dom).spec.title, title)
  assert.deepEqual(state(dom).spec.custom, ['<img src=x>'])
  dom.window.close()
})
