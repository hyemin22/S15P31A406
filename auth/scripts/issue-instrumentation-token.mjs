import { open, readFile, unlink } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const purposes = new Set(['HEALTH_CHECK', 'PROMETHEUS', 'METRICS_TARGETS', 'OPS_DEPLOYMENT_INTERNAL', 'DEPLOYMENT_OPS_INTERNAL'])
const compactJwt = /^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/

export async function issueToken({ origin, adminTokenFile, purpose, output }, request = fetch) {
  const address = new URL(origin)
  if (address.protocol !== 'https:' || address.username || address.password || address.search || address.hash || address.pathname !== '/') {
    throw new Error('인증 서버 주소는 HTTPS origin이어야 합니다.')
  }
  if (!purposes.has(purpose)) throw new Error('지원하지 않는 계측 토큰 용도입니다.')
  // 관리자 자격 증명 파일의 CR·LF는 제거하고, 내부 개행이나 잘못된 토큰은 거절합니다.
  const adminToken = (await readFile(adminTokenFile, 'utf8')).trim()
  if (!compactJwt.test(adminToken)) throw new Error('관리자 액세스 토큰 파일 형식이 올바르지 않습니다.')
  const response = await request(new URL('/api/v1/auth/service-tokens', address), {
    method: 'POST',
    redirect: 'error',
    signal: AbortSignal.timeout(10000),
    headers: { Authorization: 'Bearer ' + adminToken, 'Content-Type': 'application/json' },
    body: JSON.stringify({ purpose }),
  })
  if (response.status !== 201) throw new Error('계측 토큰 발급 실패: HTTP ' + response.status)
  const { data } = await response.json()
  if (data?.purpose !== purpose || data?.tokenType !== 'Bearer' || typeof data?.accessToken !== 'string' || !compactJwt.test(data.accessToken)) {
    throw new Error('발급 응답의 JWT 형식이나 용도가 올바르지 않습니다.')
  }
  // 검증을 마친 뒤에만 파일을 만들며, 기존 토큰 파일은 덮어쓰지 않습니다.
  const file = await open(output, 'wx', 0o600)
  try {
    await file.writeFile(data.accessToken, 'utf8')
  } catch {
    await file.close()
    await unlink(output)
    throw new Error('계측 토큰 파일 저장에 실패했습니다.')
  } finally {
    await file.close()
  }
  return { purpose, output }
}

async function main(args) {
  const options = {}
  const names = new Map([['--auth-origin', 'origin'], ['--admin-token-file', 'adminTokenFile'], ['--purpose', 'purpose'], ['--output', 'output']])
  for (let index = 0; index < args.length; index += 2) {
    const name = names.get(args[index])
    const value = args[index + 1]
    if (!name || !value || value.startsWith('--') || options[name]) throw new Error('발급 도구 인자를 확인해 주세요.')
    options[name] = value
  }
  if (Object.keys(options).length !== names.size) throw new Error('--auth-origin, --admin-token-file, --purpose, --output이 필요합니다.')
  await issueToken(options)
  console.log('계측 JWT를 지정한 파일에 저장했습니다. 토큰 원문은 출력하지 않습니다.')
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  main(process.argv.slice(2)).catch(() => {
    // 응답 본문·네트워크 예외에 자격 증명이 섞여도 로그로 내보내지 않습니다.
    console.error('계측 JWT 발급에 실패했습니다. 관리자 권한·인증 서버·출력 파일 경로를 확인해 주세요.')
    process.exitCode = 1
  })
}
