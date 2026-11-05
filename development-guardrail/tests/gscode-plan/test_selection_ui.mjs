import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('../../plugins/gscode/skills/gscode-plan/scripts/selection-ui.ps1', import.meta.url))
const powershell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
const featureOptionsPath = path.join(mkdtempSync(path.join(os.tmpdir(), 'gscode-feature-options-')), 'feature-options.json')
// 입력 전달 계약을 검증한다. 이 입력이 사용자 요구를 올바르게 해석했는지는 대화 사전 기준으로 따로 검토한다.
// 업무 기능 대신 선택 개수·화면 유형·임의 ID로 공통 선택 계약을 검증한다.
const uiTypes = ['form', 'list', 'detail', 'approval', 'chart', 'cards', 'table', 'other']
function makeOptions(prefix, count, offset = 0) {
  return Array.from({ length: count }, (_, index) => ({
    label: `기능 ${index + 1}`,
    value: `${prefix}-${index + 1}`,
    description: `이번 앱에서 요청한 기능 ${index + 1}입니다.`,
    uiType: uiTypes[(offset + index) % uiTypes.length],
  }))
}
const scenarios = [
  { name: '선택지 2개', options: makeOptions('two-options', 2) },
  { name: '선택지 3개', options: makeOptions('three-options', 3, 2) },
  { name: '선택지 4개', options: makeOptions('four-options', 4, 5) },
]
const featureOptions = makeOptions('feature', 4)
const featureIds = featureOptions.map(option => option.value)
writeFileSync(featureOptionsPath, JSON.stringify({ options: featureOptions }, null, 2), 'utf8')
// 실제 앱에서 만든 선택지 파일에도 같은 계약을 적용할 수 있다. 기본 구조 검증 사례는 항상 유지한다.
if (process.env.GSCODE_SELECTION_TEST_SPEC) {
  const optionsPath = path.resolve(process.env.GSCODE_SELECTION_TEST_SPEC)
  const spec = JSON.parse(readFileSync(optionsPath, 'utf8').replace(/^\uFEFF/, ''))
  const options = spec.options ?? spec.features?.map(feature => ({
    label: feature.name, value: feature.id, description: feature.description, uiType: feature.uiType,
  }))
  assert.ok(Array.isArray(options), '앱 선택지 파일에는 options 또는 features 배열이 필요합니다.')
  scenarios.push({ name: '지정한 앱의 선택지', options, optionsPath })
}
function run(...args) {
  return runWithEnv(process.env, ...args)
}
function runWithEnv(env, ...args) {
  return JSON.parse(execFileSync(powershell, ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', script, ...args], {
    env, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true, timeout: 15000,
  }).trim())
}
async function session(questionId, selected, check, sessionRoot, optionsPath = featureOptionsPath, questionPath) {
  const args = ['-Action', 'Start', '-QuestionId', questionId]
  if (questionPath) args.push('-QuestionPath', questionPath)
  else if (questionId === 'features') args.push('-OptionsPath', optionsPath)
  if (selected) args.push('-Selected', selected)
  if (sessionRoot) args.push('-SessionRoot', sessionRoot)
  const state = run(...args)
  try {
    assert.equal(state.state, 'pending')
    assert.equal(state.confirmed, false)
    await check(state)
  } finally {
    if (run('-Action', 'Status', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot).state === 'pending') run('-Action', 'Cancel', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot)
  }
}
function post(state, body, origin = new URL(state.url).origin, action = 'answer') {
  return fetch(state.url + 'api/' + action, {
    method: 'POST', headers: { 'Content-Type': 'application/json', Origin: origin }, body: JSON.stringify(body),
  })
}
for (const multiSelect of [false, true]) {
  test(`일반 승인 질문도 ${multiSelect ? '체크박스' : '라디오'} 모드로 확정·취소를 구분한다`, async () => {
    const id = multiSelect ? 'release_scope' : 'inquiry_confirm'
    const questionPath = path.join(mkdtempSync(path.join(os.tmpdir(), 'gscode-question-')), 'question.json')
    const options = [
      { label: '첫 번째 선택', value: 'first', description: '첫 번째 선택 설명' },
      { label: '두 번째 선택', value: 'second', description: '두 번째 선택 설명' },
      { label: '진행하지 않기', value: 'cancel', description: '전송하지 않음' },
    ]
    const question = { id, title: '어떻게 진행할까요?', multiSelect, options }
    writeFileSync(questionPath, JSON.stringify(question), 'utf8')
    await session(id, '', async state => {
      const shown = await (await fetch(state.url + 'api/question')).json()
      assert.equal(shown.multiSelect, multiSelect)
      assert.deepEqual(shown.options, options)
      assert.equal(run('-Action', 'Status', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot).confirmed, false)
      if (!multiSelect) {
        assert.equal((await post(state, { selected: ['first', 'second'], custom: '' })).status, 400)
      }
      const selected = multiSelect ? ['first', 'second'] : ['first']
      assert.equal((await post(state, { selected, custom: '' })).status, 200)
      const answer = run('-Action', 'Status', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot)
      assert.equal(answer.questionId, id)
      assert.equal(answer.confirmed, true)
      assert.deepEqual(answer.selected, selected)
      assert.equal(answer.creationApproved, undefined)
    }, undefined, undefined, questionPath)
    await session(id, '', async state => {
      assert.equal((await post(state, {}, undefined, 'cancel')).status, 200)
      const answer = run('-Action', 'Status', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot)
      assert.equal(answer.state, 'cancelled')
      assert.equal(answer.confirmed, false)
    }, undefined, undefined, questionPath)
  })
}
test('일반 질문의 ID 불일치·문자열 선택 모드·중복 값은 표시 전에 거절한다', () => {
  const questionPath = path.join(mkdtempSync(path.join(os.tmpdir(), 'gscode-invalid-question-')), 'question.json')
  const valid = { id: 'deploy_confirm', title: '올릴까요?', multiSelect: false, options: [
    { label: '올리기', value: 'send', description: '' },
    { label: '취소', value: 'cancel', description: '' },
  ] }
  for (const invalid of [
    { ...valid, id: 'inquiry_confirm' },
    { ...valid, multiSelect: 'false' },
    { ...valid, options: [valid.options[0], valid.options[0]] },
  ]) {
    writeFileSync(questionPath, JSON.stringify(invalid), 'utf8')
    assert.throws(() => run('-Action', 'Start', '-QuestionId', 'deploy_confirm', '-QuestionPath', questionPath))
  }
})
for (const scenario of scenarios) {
  test(`${scenario.name}: 실제 선택 화면과 입력받은 선택지를 제공하고 선택·직접 입력을 한 번에 저장한다`, async () => {
    const optionsPath = scenario.optionsPath ?? path.join(mkdtempSync(path.join(os.tmpdir(), 'gscode-case-')), 'options.json')
    if (!scenario.optionsPath) writeFileSync(optionsPath, JSON.stringify({ options: scenario.options }), 'utf8')
    const ids = scenario.options.map(option => option.value)
    const initial = ids.slice(0, 2)
    const custom = '추가로 요청한 내용: 한글·기호 <입력> & "설명"'
    await session('features', initial.join(','), async state => {
      const page = await fetch(state.url)
      assert.equal(page.status, 200)
      assert.ok(page.headers.get('content-security-policy').includes("default-src 'self'"))
      const html = await page.text()
      const js = html.match(/src="([^\"]+\.js)"/)
      assert.ok(js)
      const asset = await fetch(new URL(js[1], state.url))
      assert.equal(asset.status, 200)
      assert.ok(asset.headers.get('content-type').startsWith('text/javascript'))
      const question = await (await fetch(state.url + 'api/question')).json()
      assert.equal(question.multiSelect, true)
      assert.deepEqual(question.exclusive, [], '배타 항목이 없어도 null이 아닌 배열을 반환한다')
      assert.deepEqual(question.options, scenario.options)
      assert.deepEqual(question.selected, initial)
      assert.equal((await post(state, { selected: ids, custom })).status, 200)
      const answer = run('-Action', 'Wait', '-SessionId', state.sessionId, '-TimeoutSeconds', '1')
      assert.equal(answer.state, 'completed')
      assert.equal(answer.confirmed, true)
      assert.deepEqual(answer.selected, ids)
      assert.equal(answer.custom, custom)
      assert.equal(answer.creationApproved, undefined)
    }, undefined, optionsPath)
  })
}

test('선택지에 없는 기능도 직접 입력으로만 답할 수 있고 다른 항목의 승인으로 바뀌지 않는다', async () => {
  await session('features', '', async state => {
    const custom = '목록에 없는 기능: 요청자가 적은 내용과 기호 <>&"를 그대로 남겨 주세요.'
    assert.equal((await post(state, { selected: [], custom })).status, 200)
    const answer = run('-Action', 'Wait', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot, '-TimeoutSeconds', '1')
    assert.equal(answer.confirmed, true)
    assert.deepEqual(answer.selected, [])
    assert.equal(answer.custom, custom)
    assert.equal(answer.creationApproved, undefined)
  })
})

test('서로 다른 앱의 입력을 연속으로 사용해도 선택지와 답변이 섞이지 않는다', async () => {
  const optionsPath = path.join(mkdtempSync(path.join(os.tmpdir(), 'gscode-app-options-')), 'options.json')
  const completed = []
  let previousSelection = []
  // 같은 입력 파일을 다른 앱의 내용으로 바꿨다가 되돌려도 이전 선택지가 재사용되지 않아야 한다.
  for (const options of [...scenarios.slice(0, 3).map(scenario => scenario.options), scenarios[0].options]) {
    writeFileSync(optionsPath, JSON.stringify({ options }), 'utf8')
    await session('features', '', async state => {
      const question = await (await fetch(state.url + 'api/question')).json()
      assert.deepEqual(question.options, options)
      assert.deepEqual(question.selected, [])
      if (previousSelection.length) {
        assert.equal((await post(state, { selected: previousSelection, custom: '' })).status, 400)
        assert.equal(run('-Action', 'Status', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot).confirmed, false)
      }
      const selected = [options[0].value, options.at(-1).value]
      assert.equal((await post(state, { selected, custom: '' })).status, 200)
      const answer = run('-Action', 'Wait', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot, '-TimeoutSeconds', '1')
      assert.equal(answer.confirmed, true)
      assert.deepEqual(answer.selected, selected)
      completed.push({ state, selected })
      previousSelection = selected
    }, undefined, optionsPath)
  }
  for (const { state, selected } of completed) {
    const answer = run('-Action', 'Status', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot)
    assert.deepEqual(answer.selected, selected, '다른 앱을 처리한 뒤에도 이전 답변은 그대로 보존한다')
  }
})

test('상태 파일이 잠시 잠겨도 시작 상태를 정상적으로 읽는다', async () => {
  await session('features', featureIds[0], async state => {
    const statePath = path.join(state.sessionRoot, 'gscode-selection-' + state.sessionId, 'state.json')
    const command = `$stream = [IO.File]::Open('${statePath.replaceAll("'", "''")}', [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::None); try { [Console]::Out.WriteLine('locked'); [Console]::Out.Flush(); Start-Sleep -Milliseconds 1200 } finally { $stream.Dispose() }`
    const worker = spawn(powershell, ['-NoProfile', '-NonInteractive', '-EncodedCommand', Buffer.from(command, 'utf16le').toString('base64')], { windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
    try {
      await new Promise((resolve, reject) => {
        let output = ''
        worker.stdout.on('data', chunk => {
          output += chunk
          if (output.includes('locked')) resolve()
        })
        worker.once('error', reject)
        worker.once('exit', () => reject(new Error('State lock worker exited before readiness')))
      })
      const result = run('-Action', 'Status', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot)
      assert.equal(result.state, 'pending')
      assert.equal(result.confirmed, false)
      if (worker.exitCode === null) await once(worker, 'exit')
    } finally {
      if (worker.exitCode === null) worker.kill()
    }
  })
})

test('샌드박스의 임시 폴더가 달라도 시작 때 반환한 경로로 같은 선택 결과를 읽는다', async () => {
  const otherTemp = mkdtempSync(path.join(os.tmpdir(), 'gscode-other-temp-'))
  await session('features', featureIds[0], async state => {
    assert.ok(path.isAbsolute(state.sessionRoot))
    assert.equal((await post(state, { selected: [featureIds[0], featureIds[2]], custom: '' })).status, 200)
    const answer = runWithEnv({ ...process.env, TEMP: otherTemp, TMP: otherTemp }, '-Action', 'Wait', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot, '-TimeoutSeconds', '1')
    assert.equal(answer.confirmed, true)
    assert.deepEqual(answer.selected, [featureIds[0], featureIds[2]])
  })
})
test('단일 선택 질문은 여러 값 전송을 거절하고 하나만 저장한다', async () => {
  await session('design', '', async state => {
    const question = await (await fetch(state.url + 'api/question')).json()
    assert.equal(question.multiSelect, false)
    assert.equal((await post(state, { selected: ['accept', 'alternative'], custom: '' })).status, 400)
    assert.equal(run('-Action', 'Status', '-SessionId', state.sessionId).confirmed, false)
    assert.equal((await post(state, { selected: ['accept'], custom: '' })).status, 200)
    assert.deepEqual(run('-Action', 'Status', '-SessionId', state.sessionId).selected, ['accept'])
  })
})
test('자료 연결을 선택하지 않아도 입력·수정·업로드를 고를 수 있고 보기 전용 혼합은 거절한다', async () => {
  await session('data_sources', '', async state => {
    assert.equal((await post(state, { selected: ['none'], custom: '' })).status, 200)
    assert.deepEqual(run('-Action', 'Status', '-SessionId', state.sessionId).selected, ['none'])
  })
  await session('data_input', '', async state => {
    const question = await (await fetch(state.url + 'api/question')).json()
    assert.deepEqual(question.exclusive, ['read_only'])
    assert.equal((await post(state, { selected: ['read_only', 'file_upload'], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: ['not-an-input-option'], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: ['record_input', 'record_update', 'file_upload'], custom: '' })).status, 200)
    assert.deepEqual(run('-Action', 'Status', '-SessionId', state.sessionId).selected, ['record_input', 'record_update', 'file_upload'])
  })
})
test('자료 종류도 복수 선택하며 자료 없음 혼합은 거절한다', async () => {
  await session('data_sources', '', async state => {
    assert.equal((await post(state, { selected: ['none', 'internal'], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: ['internal', 'file', 'public_api'], custom: '' })).status, 200)
    assert.deepEqual(run('-Action', 'Status', '-SessionId', state.sessionId).selected, ['internal', 'file', 'public_api'])
  })
})
test('외부 Origin·잘못된 세션 경로·미등록 값은 선택을 확정하지 않는다', async () => {
  await session('features', '', async state => {
    assert.equal((await post(state, { selected: [featureIds[0]], custom: '' }, 'https://other.example.test')).status, 403)
    const wrong = new URL('/not-the-session/api/question', state.url)
    assert.equal((await fetch(wrong)).status, 404)
    assert.equal((await post(state, { selected: ['unknown'], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: [], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: [featureIds[0]], custom: '', creationApproved: true })).status, 400)
    assert.equal(run('-Action', 'Status', '-SessionId', state.sessionId).state, 'pending')
  })
})
test('취소는 확인된 답과 구분하고 화면을 종료한다', async () => {
  await session('features', featureIds[0], async state => {
    assert.equal((await post(state, {}, undefined, 'cancel')).status, 200)
    const result = run('-Action', 'Status', '-SessionId', state.sessionId)
    assert.equal(result.state, 'cancelled')
    assert.equal(result.confirmed, false)
    assert.equal(result.selected, undefined)
  })
})


test('쓰기만 허용하고 이름 변경·삭제를 거부한 폴더에서도 복수 선택을 완료한다', async () => {
  const fixture = mkdtempSync(path.join(os.tmpdir(), 'gscode-no-rename-'))
  const selectionRoot = path.join(fixture, 'sessions')
  const backupPath = path.join(fixture, 'original-acl.txt')
  const literal = value => "'" + value.replaceAll("'", "''") + "'"
  function acl(command) {
    return execFileSync(powershell, ['-NoProfile', '-NonInteractive', '-EncodedCommand', Buffer.from("$ErrorActionPreference='Stop'; " + command, 'utf16le').toString('base64')], {
      encoding: 'utf8', windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'], timeout: 15000,
    })
  }
  try {
    acl(`
      $folder=${literal(selectionRoot)}
      $null=[IO.Directory]::CreateDirectory($folder)
      $original=Get-Acl -LiteralPath $folder
      [IO.File]::WriteAllText(${literal(backupPath)}, $original.GetSecurityDescriptorSddlForm([Security.AccessControl.AccessControlSections]::All))
      $sid=[Security.Principal.WindowsIdentity]::GetCurrent().User
      $rule=[Security.AccessControl.FileSystemAccessRule]::new($sid, 'Delete,DeleteSubdirectoriesAndFiles', 'ContainerInherit,ObjectInherit', 'None', 'Deny')
      $original.AddAccessRule($rule)
      Set-Acl -LiteralPath $folder -AclObject $original
      $probe=Join-Path $folder 'probe.tmp'
      [IO.File]::WriteAllText($probe, 'fixture')
      $blocked=$false
      try { [IO.File]::Move($probe, (Join-Path $folder 'probe.json')) } catch [UnauthorizedAccessException] { $blocked=$true }
      if(-not $blocked){ throw 'Fixture must deny rename while allowing file creation.' }
    `)
    await session('features', featureIds.slice(0, 2).join(','), async state => {
      assert.equal((await post(state, { selected: featureIds, custom: '' })).status, 200)
      const answer = run('-Action', 'Wait', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot, '-TimeoutSeconds', '1')
      assert.equal(answer.state, 'completed')
      assert.equal(answer.confirmed, true)
      assert.deepEqual(answer.selected, featureIds)
    }, selectionRoot)
  } finally {
    // 이번 테스트에서 만든 폴더의 ACL만 원래 값으로 되돌린다.
    acl(`
      if(Test-Path -LiteralPath ${literal(backupPath)}) {
        $original=Get-Acl -LiteralPath ${literal(selectionRoot)}
        $original.SetSecurityDescriptorSddlForm([IO.File]::ReadAllText(${literal(backupPath)}))
        Set-Acl -LiteralPath ${literal(selectionRoot)} -AclObject $original
      }
    `)
  }
})
