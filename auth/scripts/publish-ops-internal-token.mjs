import { execFile } from 'node:child_process'
import { createPublicKey, verify } from 'node:crypto'
import { mkdtemp, readFile, rmdir, unlink, writeFile } from 'node:fs/promises'
import { dirname, join, resolve } from 'node:path'
import { promisify } from 'node:util'
import { pathToFileURL } from 'node:url'

const execute = promisify(execFile)
// 내부 호출 JWT의 용도별 클레임·SSM 경로·차트 값입니다. 운영 관리 → 배포 플랫폼(ADR 0021)이 기본이고,
// 배포 플랫폼 → 운영 관리(앱 로그, ADR 0036)는 --purpose DEPLOYMENT_OPS_INTERNAL로 등록합니다.
const internalPurposes = {
  OPS_DEPLOYMENT_INTERNAL: {
    subject: 'ops-backend', scope: 'deployment:internal', audience: 'gscode-deployment-internal',
    parameterPath: '/service-tokens/ops-deployment-internal', chartKey: 'opsDeploymentInternal',
    description: 'GSCode ops to deployment internal service JWT (ADR 0021)',
  },
  DEPLOYMENT_OPS_INTERNAL: {
    subject: 'deployment-backend', scope: 'ops:internal', audience: 'gscode-ops-internal',
    parameterPath: '/service-tokens/deployment-ops-internal', chartKey: 'deploymentOpsInternal',
    description: 'GSCode deployment to ops internal service JWT (ADR 0036)',
  },
}
const maxLifetimeSeconds = 365 * 24 * 60 * 60

async function aws(args) {
  const { stdout } = await execute('aws', args, {
    encoding: 'utf8', windowsHide: true, timeout: 30000, maxBuffer: 1024 * 1024,
    env: { ...process.env, AWS_PAGER: '', AWS_CLI_AUTO_PROMPT: 'off' },
  })
  return stdout
}

async function awsJson(run, args) {
  try {
    return JSON.parse(await run(args))
  } catch {
    // AWS 응답·예외에는 비밀값이 섞일 수 있으므로 출력하지 않습니다.
    throw new Error('AWS CLI 요청에 실패했습니다. 계정·리전·권한을 확인해 주세요.')
  }
}

function validateToken(token, publicKeyPem, issuer, now, purpose) {
  try {
    if (Buffer.byteLength(token) > 4096 || !/^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/.test(token)) throw new Error()
    const [header, payload, signature] = token.split('.')
    const algorithm = JSON.parse(Buffer.from(header, 'base64url').toString('utf8')).alg
    const claims = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'))
    const key = createPublicKey(publicKeyPem)
    if (key.asymmetricKeyType !== 'rsa' || key.asymmetricKeyDetails.modulusLength < 2048 || algorithm !== 'RS256') throw new Error()
    if (!verify('RSA-SHA256', Buffer.from(header + '.' + payload), key, Buffer.from(signature, 'base64url'))) throw new Error()
    if (claims.iss !== issuer || claims.sub !== purpose.subject || claims.token_use !== 'instrumentation' ||
        claims.scope !== purpose.scope || !Array.isArray(claims.aud) || claims.aud.length !== 1 ||
        claims.aud[0] !== purpose.audience || !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(claims.jti) ||
        !Number.isInteger(claims.iat) || !Number.isInteger(claims.exp) || claims.iat > now || claims.exp <= now ||
        claims.exp <= claims.iat || claims.exp - claims.iat > maxLifetimeSeconds ||
        (claims.nbf !== undefined && (!Number.isInteger(claims.nbf) || claims.nbf > now))) throw new Error()
  } catch {
    throw new Error('JWT 서명·발급자·만료·내부 호출 용도를 확인해 주세요.')
  }
}

/** 인증 서버가 발급한 JWT를 검증해 SSM에 등록합니다. Kubernetes Secret은 차트의 ExternalSecret이 만듭니다. */
export async function publishToken(options, run = aws, now = Math.floor(Date.now() / 1000)) {
  const { tokenFile, publicKeyFile, issuer, region, expectedAccountId, profile, replace = false, ssmPrefix = '/gscode/prod',
    purpose: purposeName = 'OPS_DEPLOYMENT_INTERNAL' } = options
  const purpose = Object.hasOwn(internalPurposes, purposeName) ? internalPurposes[purposeName] : undefined
  if (!purpose || !tokenFile || !publicKeyFile || typeof issuer !== 'string' || !issuer.trim() ||
      !/^[a-z]{2}(?:-[a-z0-9]+)+-\d+$/.test(region ?? '') || !/^\d{12}$/.test(expectedAccountId ?? '') ||
      !/^\/[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)*$/.test(ssmPrefix) || ssmPrefix.split('/').includes('..') ||
      (profile !== undefined && (typeof profile !== 'string' || !profile.trim())) || typeof replace !== 'boolean') {
    throw new Error('토큰 파일·공개키·발급자·AWS 계정·리전·SSM 경로를 확인해 주세요.')
  }
  const token = await readFile(tokenFile, 'utf8')
  validateToken(token, await readFile(publicKeyFile, 'utf8'), issuer, now, purpose)
  const globalArgs = ['--region', region, '--output', 'json', '--no-cli-pager', ...(profile ? ['--profile', profile] : [])]
  const identity = await awsJson(run, [...globalArgs, 'sts', 'get-caller-identity'])
  if (identity.Account !== expectedAccountId) throw new Error('AWS 계정이 예상 계정과 다릅니다. 등록하지 않았습니다.')

  // 검증한 내용을 고정해 AWS CLI가 읽게 합니다. 원문을 프로세스 인자에 넣지 않습니다.
  // 원본 파일과 같은 접근 제한 디렉터리 아래에서 만들고 성공·실패 모두 정리합니다.
  const directory = await mkdtemp(join(dirname(resolve(tokenFile)), '.gscode-ops-token-'))
  const snapshot = join(directory, 'token')
  try {
    await writeFile(snapshot, token, { encoding: 'utf8', mode: 0o600, flag: 'wx' })
    const parameterName = ssmPrefix + purpose.parameterPath
    const result = await awsJson(run, [...globalArgs, 'ssm', 'put-parameter',
      '--name', parameterName, '--type', 'SecureString', '--tier', 'Standard',
      '--description', purpose.description,
      '--value', 'file://' + snapshot, replace ? '--overwrite' : '--no-overwrite'])
    if (!Number.isInteger(result.Version) || result.Version < 1) throw new Error('SSM 등록 응답을 확인해 주세요.')
    return { parameterName, version: result.Version, chartKey: purpose.chartKey }
  } finally {
    await unlink(snapshot).catch((error) => { if (error.code !== 'ENOENT') throw error })
    await rmdir(directory)
  }
}

async function main(args) {
  const options = {}
  const names = new Map([
    ['--token-file', 'tokenFile'], ['--public-key-file', 'publicKeyFile'], ['--issuer', 'issuer'],
    ['--aws-region', 'region'], ['--expected-account-id', 'expectedAccountId'],
    ['--aws-profile', 'profile'], ['--ssm-prefix', 'ssmPrefix'], ['--purpose', 'purpose'],
  ])
  for (let index = 0; index < args.length; index++) {
    if (args[index] === '--replace' && !options.replace) { options.replace = true; continue }
    const name = names.get(args[index])
    const value = args[++index]
    if (!name || !value || value.startsWith('--') || options[name] !== undefined) throw new Error('등록 도구 인자를 확인해 주세요.')
    options[name] = value
  }
  const { parameterName, version, chartKey } = await publishToken(options)
  console.log('SSM SecureString 등록 완료: ' + parameterName + ' (version ' + version + ')')
  console.log('Secret 생성·주입은 승인 후 플랫폼 차트의 ' + chartKey + '.enabled=true로 활성화합니다.')
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  main(process.argv.slice(2)).catch(() => {
    console.error('서비스 JWT 등록에 실패했습니다. JWT·공개키·계정·권한과 기존 파라미터 존재 여부를 확인해 주세요.')
    process.exitCode = 1
  })
}
