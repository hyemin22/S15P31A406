import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { generateKeyPairSync, randomUUID, sign } from 'node:crypto'
import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import { publishToken } from '../publish-ops-internal-token.mjs'

const now = 1803513600
const issuer = 'https://auth.example.invalid'
const signingKey = generateKeyPairSync('rsa', { modulusLength: 2048 })
const publicKey = signingKey.publicKey.export({ type: 'spki', format: 'pem' })
const jwt = (customize = {}, key = signingKey.privateKey, algorithm = 'RS256') => {
  const header = Buffer.from(JSON.stringify({ alg: algorithm })).toString('base64url')
  const payload = Buffer.from(JSON.stringify({
    iss: issuer, sub: 'ops-backend', aud: ['gscode-deployment-internal'], scope: 'deployment:internal',
    token_use: 'instrumentation', iat: now, exp: now + 90 * 24 * 60 * 60, jti: randomUUID(), ...customize,
  })).toString('base64url')
  return header + '.' + payload + '.' + sign('RSA-SHA256', Buffer.from(header + '.' + payload), key).toString('base64url')
}

async function fixture(t) {
  const directory = await mkdtemp(join(tmpdir(), 'gscode-token-publish-'))
  t.after(async () => {
    assert.equal(dirname(directory), tmpdir())
    assert.ok(directory.startsWith(join(tmpdir(), 'gscode-token-publish-')))
    await rm(directory, { recursive: true, force: true })
  })
  const tokenFile = join(directory, 'ops.token')
  const publicKeyFile = join(directory, 'public.pem')
  const token = jwt()
  await writeFile(tokenFile, token, { mode: 0o600 })
  await writeFile(publicKeyFile, publicKey)
  return { directory, token, options: { tokenFile, publicKeyFile, issuer, region: 'us-east-2', expectedAccountId: '123456789012' } }
}

test('검증한 JWT를 인자에 노출하지 않고 SecureString으로 등록한 뒤 임시 파일을 지운다', async (t) => {
  const { directory, token, options } = await fixture(t)
  const calls = []
  let snapshot
  const result = await publishToken(options, async (args) => {
    calls.push(args)
    assert.ok(!args.join(' ').includes(token))
    if (args.includes('get-caller-identity')) return JSON.stringify({ Account: options.expectedAccountId })
    assert.ok(args.includes('SecureString'))
    assert.ok(args.includes('Standard'))
    assert.ok(args.includes('--no-overwrite'))
    assert.ok(!args.includes('--overwrite'))
    snapshot = args[args.indexOf('--value') + 1].slice('file://'.length)
    assert.equal(await readFile(snapshot, 'utf8'), token)
    return JSON.stringify({ Version: 1 })
  }, now)
  assert.equal(calls.length, 2)
  assert.deepEqual(result, { parameterName: '/gscode/prod/service-tokens/ops-deployment-internal', version: 1, chartKey: 'opsDeploymentInternal' })
  await assert.rejects(readFile(snapshot), { code: 'ENOENT' })
  assert.equal(await readFile(options.tokenFile, 'utf8'), token)
  assert.deepEqual((await readdir(directory)).sort(), ['ops.token', 'public.pem'])
})

test('배포 플랫폼 → 운영 관리 용도는 그 용도의 클레임만 받고 별도 SSM 경로에 등록한다', async (t) => {
  const { options } = await fixture(t)
  const deploymentToken = jwt({ sub: 'deployment-backend', aud: ['gscode-ops-internal'], scope: 'ops:internal' })
  await writeFile(options.tokenFile, deploymentToken, { mode: 0o600 })
  const names = []
  const run = async (args) => {
    if (args.includes('get-caller-identity')) return JSON.stringify({ Account: options.expectedAccountId })
    names.push(args[args.indexOf('--name') + 1])
    return JSON.stringify({ Version: 3 })
  }
  const result = await publishToken({ ...options, purpose: 'DEPLOYMENT_OPS_INTERNAL' }, run, now)
  assert.deepEqual(result, { parameterName: '/gscode/prod/service-tokens/deployment-ops-internal', version: 3, chartKey: 'deploymentOpsInternal' })
  assert.deepEqual(names, ['/gscode/prod/service-tokens/deployment-ops-internal'])

  // 용도를 바꿔 등록하지 못하게, 다른 용도의 토큰과 모르는 용도는 AWS 호출 전에 거절합니다.
  await assert.rejects(publishToken(options, run, now), /내부 호출 용도/)
  await writeFile(options.tokenFile, jwt(), { mode: 0o600 })
  await assert.rejects(publishToken({ ...options, purpose: 'DEPLOYMENT_OPS_INTERNAL' }, run, now), /내부 호출 용도/)
  await assert.rejects(publishToken({ ...options, purpose: 'HEALTH_CHECK' }, run, now), /SSM 경로/)
  assert.equal(names.length, 1)
})

test('다른 계정이면 SSM에 쓰지 않는다', async (t) => {
  const { options } = await fixture(t)
  let calls = 0
  await assert.rejects(publishToken(options, async (args) => {
    calls++
    assert.ok(args.includes('get-caller-identity'))
    return JSON.stringify({ Account: '999999999999' })
  }, now), /예상 계정/)
  assert.equal(calls, 1)
})

test('발급자·용도·만료·서명·최대 수명이 잘못되면 AWS 호출 전에 거절한다', async (t) => {
  const { options } = await fixture(t)
  const wrongKey = generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey
  const invalid = [
    jwt({ iss: 'https://other.example.invalid' }), jwt({ sub: 'other-caller' }),
    jwt({ aud: ['gscode-app-access'] }), jwt({ aud: ['gscode-deployment-internal', 'other'] }),
    jwt({ scope: 'deployment:internal extra' }), jwt({ token_use: 'access' }), jwt({ jti: 'not-a-uuid' }),
    jwt({ exp: now }), jwt({ iat: now + 1 }), jwt({ nbf: now + 1 }), jwt({ exp: now + 366 * 24 * 60 * 60 }),
    jwt({}, wrongKey), jwt({}, signingKey.privateKey, 'HS256'), jwt() + '\r\n', 'not-a-jwt',
  ]
  let called = false
  for (const token of invalid) {
    await writeFile(options.tokenFile, token)
    await assert.rejects(publishToken(options, async () => { called = true }, now), /JWT 서명/)
  }
  assert.equal(called, false)
})

test('교체 옵션을 명시한 경우에만 기존 파라미터 덮어쓰기를 요청한다', async (t) => {
  const { options } = await fixture(t)
  const result = await publishToken({ ...options, replace: true, profile: 'gscode-test', ssmPrefix: '/gscode/staging' }, async (args) => {
    assert.equal(args[args.indexOf('--profile') + 1], 'gscode-test')
    if (args.includes('get-caller-identity')) return JSON.stringify({ Account: options.expectedAccountId })
    assert.ok(args.includes('--overwrite'))
    assert.ok(!args.includes('--no-overwrite'))
    assert.equal(args[args.indexOf('--name') + 1], '/gscode/staging/service-tokens/ops-deployment-internal')
    return JSON.stringify({ Version: 2 })
  }, now)
  assert.equal(result.version, 2)
})

test('AWS 실패 응답의 토큰을 숨기고 임시 파일은 지우며 원본 파일은 보존한다', async (t) => {
  const { directory, token, options } = await fixture(t)
  await assert.rejects(publishToken(options, async (args) => {
    if (args.includes('get-caller-identity')) return JSON.stringify({ Account: options.expectedAccountId })
    throw new Error('synthetic failure containing ' + token)
  }, now), (error) => {
    assert.ok(!error.message.includes(token))
    assert.match(error.message, /AWS CLI/)
    return true
  })
  assert.deepEqual((await readdir(directory)).sort(), ['ops.token', 'public.pem'])
  assert.equal(await readFile(options.tokenFile, 'utf8'), token)
})

test('잘못된 옵션은 AWS 호출 전에 거절한다', async (t) => {
  const { options } = await fixture(t)
  let called = false
  for (const customize of [{ expectedAccountId: 'wrong' }, { region: '' }, { ssmPrefix: '/gscode/../prod' }, { replace: 'true' }]) {
    await assert.rejects(publishToken({ ...options, ...customize }, async () => { called = true }, now))
  }
  assert.equal(called, false)
})

test('CLI 실패는 종료 코드 1이고 JWT 원문을 출력하지 않는다', async (t) => {
  const { token } = await fixture(t)
  const result = spawnSync(process.execPath, [fileURLToPath(new URL('../publish-ops-internal-token.mjs', import.meta.url)), '--unknown', token], {
    encoding: 'utf8', windowsHide: true,
  })
  assert.equal(result.status, 1)
  assert.equal(result.stdout, '')
  assert.ok(!result.stderr.includes(token))
})
