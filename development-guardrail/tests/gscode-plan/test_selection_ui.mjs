import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdtempSync } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('../../plugins/gscode/skills/gscode-plan/scripts/selection-ui.ps1', import.meta.url))
const powershell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
function run(...args) {
  return runWithEnv(process.env, ...args)
}
function runWithEnv(env, ...args) {
  return JSON.parse(execFileSync(powershell, ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', script, ...args], {
    env, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true, timeout: 15000,
  }).trim())
}
async function session(questionId, selected, check, sessionRoot) {
  const args = ['-Action', 'Start', '-QuestionId', questionId]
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
test('실제 로컬 화면·정적 파일을 제공하고 네 기능을 완료 한 번으로 저장한다', async () => {
  await session('features', 'trend,departments', async state => {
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
    assert.deepEqual(question.selected, ['trend', 'departments'])
    assert.equal((await post(state, { selected: ['trend', 'departments', 'kpi', 'table'], custom: '' })).status, 200)
    const answer = run('-Action', 'Wait', '-SessionId', state.sessionId, '-TimeoutSeconds', '1')
    assert.equal(answer.state, 'completed')
    assert.equal(answer.confirmed, true)
    assert.deepEqual(answer.selected, ['trend', 'departments', 'kpi', 'table'])
    assert.equal(answer.creationApproved, undefined)
  })
})

test('상태 파일이 잠시 잠겨도 시작 상태를 정상적으로 읽는다', async () => {
  await session('features', 'trend', async state => {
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
  await session('features', 'trend', async state => {
    assert.ok(path.isAbsolute(state.sessionRoot))
    assert.equal((await post(state, { selected: ['trend', 'kpi'], custom: '' })).status, 200)
    const answer = runWithEnv({ ...process.env, TEMP: otherTemp, TMP: otherTemp }, '-Action', 'Wait', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot, '-TimeoutSeconds', '1')
    assert.equal(answer.confirmed, true)
    assert.deepEqual(answer.selected, ['trend', 'kpi'])
  })
})
test('단일 선택 질문은 여러 값 전송을 거절하고 하나만 저장한다', async () => {
  await session('design', '', async state => {
    const question = await (await fetch(state.url + 'api/question')).json()
    assert.equal(question.multiSelect, false)
    assert.equal((await post(state, { selected: ['one-screen', 'tabs'], custom: '' })).status, 400)
    assert.equal(run('-Action', 'Status', '-SessionId', state.sessionId).confirmed, false)
    assert.equal((await post(state, { selected: ['tabs'], custom: '' })).status, 200)
    assert.deepEqual(run('-Action', 'Status', '-SessionId', state.sessionId).selected, ['tabs'])
  })
})
test('입력·업로드는 여러 값을 저장하며 보기 전용 혼합은 거절한다', async () => {
  await session('data_input', '', async state => {
    const question = await (await fetch(state.url + 'api/question')).json()
    assert.deepEqual(question.exclusive, ['read_only'])
    assert.equal((await post(state, { selected: ['read_only', 'file_upload'], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: ['targets', 'file_upload'], custom: '' })).status, 200)
    assert.deepEqual(run('-Action', 'Status', '-SessionId', state.sessionId).selected, ['targets', 'file_upload'])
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
    assert.equal((await post(state, { selected: ['trend'], custom: '' }, 'https://other.example.test')).status, 403)
    const wrong = new URL('/not-the-session/api/question', state.url)
    assert.equal((await fetch(wrong)).status, 404)
    assert.equal((await post(state, { selected: ['unknown'], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: [], custom: '' })).status, 400)
    assert.equal((await post(state, { selected: ['trend'], custom: '', creationApproved: true })).status, 400)
    assert.equal(run('-Action', 'Status', '-SessionId', state.sessionId).state, 'pending')
  })
})
test('취소는 확인된 답과 구분하고 화면을 종료한다', async () => {
  await session('features', 'trend', async state => {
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
    await session('features', 'trend,departments', async state => {
      assert.equal((await post(state, { selected: ['trend', 'departments', 'kpi', 'table'], custom: '' })).status, 200)
      const answer = run('-Action', 'Wait', '-SessionId', state.sessionId, '-SessionRoot', state.sessionRoot, '-TimeoutSeconds', '1')
      assert.equal(answer.state, 'completed')
      assert.equal(answer.confirmed, true)
      assert.deepEqual(answer.selected, ['trend', 'departments', 'kpi', 'table'])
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
