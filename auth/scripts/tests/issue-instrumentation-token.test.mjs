import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { mkdtemp, readFile, rm, stat, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import { issueToken } from '../issue-instrumentation-token.mjs'

const syntheticJwt = 'syntheticHeader.syntheticPayload.syntheticSignature'

async function fixture(t) {
  const directory = await mkdtemp(join(tmpdir(), 'gscode-token-issue-'))
  t.after(async () => {
    assert.equal(dirname(directory), tmpdir())
    assert.ok(directory.startsWith(join(tmpdir(), 'gscode-token-issue-')))
    await rm(directory, { recursive: true, force: true })
  })
  const adminTokenFile = join(directory, 'admin.token')
  await writeFile(adminTokenFile, syntheticJwt + '\r\n')
  return { origin: 'https://auth.example.invalid', adminTokenFile, purpose: 'HEALTH_CHECK', output: join(directory, 'issued.token') }
}

const issued = (accessToken = syntheticJwt, purpose = 'HEALTH_CHECK') =>
  new Response(JSON.stringify({ data: { accessToken, tokenType: 'Bearer', purpose } }), { status: 201 })

test('CRLF 관리자 파일을 읽고 발급 JWT는 개행 없이 저장한다', async (t) => {
  const options = await fixture(t)
  await issueToken(options, async (url, request) => {
    assert.equal(url.href, 'https://auth.example.invalid/api/v1/auth/service-tokens')
    assert.equal(request.headers.Authorization, 'Bearer ' + syntheticJwt)
    assert.equal(request.redirect, 'error')
    assert.deepEqual(JSON.parse(request.body), { purpose: 'HEALTH_CHECK' })
    return issued()
  })
  assert.equal(await readFile(options.output, 'utf8'), syntheticJwt)
  if (process.platform !== 'win32') assert.equal((await stat(options.output)).mode & 0o777, 0o600)
})

test('발급 실패·빈 JWT·CRLF 응답·잘못된 용도는 파일을 만들지 않는다', async (t) => {
  const options = await fixture(t)
  const failures = [
    async () => { throw new Error('synthetic network failure') },
    async () => new Response('', { status: 401 }),
    async () => issued(''),
    async () => issued(syntheticJwt + '\r\n'),
    async () => issued(syntheticJwt, 'PROMETHEUS'),
    async () => new Response('invalid json', { status: 201 }),
  ]
  for (const request of failures) {
    await assert.rejects(issueToken(options, request))
    await assert.rejects(stat(options.output), { code: 'ENOENT' })
  }
})

test('운영 관리의 배포 플랫폼 내부 호출용 토큰을 발급해 파일에 저장한다', async (t) => {
  const options = { ...await fixture(t), purpose: 'OPS_DEPLOYMENT_INTERNAL' }
  await issueToken(options, async (_url, request) => {
    assert.deepEqual(JSON.parse(request.body), { purpose: 'OPS_DEPLOYMENT_INTERNAL' })
    return issued(syntheticJwt, options.purpose)
  })
  assert.equal(await readFile(options.output, 'utf8'), syntheticJwt)
})

test('기존 토큰 파일은 발급 성공·실패 모두 덮어쓰지 않는다', async (t) => {
  const options = await fixture(t)
  await writeFile(options.output, 'existing-token')
  await assert.rejects(issueToken(options, async () => issued()), { code: 'EEXIST' })
  await assert.rejects(issueToken(options, async () => new Response('', { status: 403 })))
  assert.equal(await readFile(options.output, 'utf8'), 'existing-token')
})

test('HTTP 주소와 잘못된 관리자 파일은 요청 전에 차단한다', async (t) => {
  const options = await fixture(t)
  let called = false
  const request = async () => { called = true; return issued() }
  await assert.rejects(issueToken({ ...options, origin: 'http://auth.example.invalid' }, request))
  await writeFile(options.adminTokenFile, syntheticJwt + '\nextra')
  await assert.rejects(issueToken(options, request))
  assert.equal(called, false)
})

test('CLI 발급 실패는 종료 코드 1이며 토큰을 출력하지 않는다', async (t) => {
  const options = await fixture(t)
  const result = spawnSync(process.execPath, [
    fileURLToPath(new URL('../issue-instrumentation-token.mjs', import.meta.url)),
    '--auth-origin', 'http://auth.example.invalid',
    '--admin-token-file', options.adminTokenFile,
    '--purpose', options.purpose,
    '--output', options.output,
  ], { encoding: 'utf8', windowsHide: true })
  assert.equal(result.status, 1)
  assert.equal(result.stdout, '')
  assert.ok(!result.stderr.includes(syntheticJwt))
  await assert.rejects(stat(options.output), { code: 'ENOENT' })
})
