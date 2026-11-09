import { authorizedFetch } from './http'
import type { LauncherClient } from '@/lib/launcher'

/** Bearer로 EXE 전용 단기 권한을 받고 전송은 브라우저에 맡긴다. 파일 전체를 Blob으로 받지 않는다. */
export async function downloadInstaller(
  onTransferError?: (message: string) => void,
): Promise<string> {
  const started = performance.now()
  const measure = (name: string, start: number, duration: number) => {
    if (typeof performance.measure === 'function')
      performance.measure(`gscode.download.${name}`, { start, duration })
  }
  const response = await authorizedFetch(
    '/api/v1/plugins/gscode/download-tickets',
    { method: 'POST' },
    {
      timeoutMs: 60000,
      onTiming: ({ authenticationMs, responseHeadersMs }) => {
        measure('authentication', started, authenticationMs)
        measure('response-headers', started + authenticationMs, responseHeadersMs)
      },
    },
  )
  if (
    response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase() !== 'application/json'
  ) {
    throw new Error(
      '다운로드 준비 응답을 확인하지 못했어요. 서버의 설치 파일 제공 상태를 확인해 주세요.',
    )
  }
  const text = await response.text()
  if (text.length > 16384) throw new Error('다운로드 준비 응답이 올바르지 않아요.')
  let data: Record<string, unknown> = {}
  try {
    const parsed: unknown = JSON.parse(text)
    if (
      parsed &&
      typeof parsed === 'object' &&
      'data' in parsed &&
      parsed.data &&
      typeof parsed.data === 'object'
    )
      data = parsed.data as Record<string, unknown>
  } catch {
    throw new Error('다운로드 준비 응답이 올바르지 않아요.')
  }
  const { downloadUrl, ticket: token, filename, sha256, expiresAt } = data
  if (
    downloadUrl !== '/api/v1/plugins/gscode/installer' ||
    typeof token !== 'string' ||
    !/^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]{43}$/.test(token) ||
    token.length > 2048 ||
    typeof filename !== 'string' ||
    !/^GSCode-Setup-\d+\.\d+\.\d+(?:--[A-Za-z0-9_-]+\.[A-Za-z0-9_-]{43})?\.exe$/.test(filename) ||
    filename.length > 200 ||
    typeof sha256 !== 'string' ||
    !/^[a-f0-9]{64}$/.test(sha256) ||
    typeof expiresAt !== 'string' ||
    !Number.isFinite(Date.parse(expiresAt))
  ) {
    throw new Error('다운로드 주소나 설치 파일 정보를 확인하지 못했어요. 다시 시도해 주세요.')
  }
  if (Date.parse(expiresAt) <= Date.now())
    throw new Error('다운로드 주소가 만료됐어요. 다운로드를 다시 눌러 주세요.')
  measure('prepared', started, performance.now() - started)

  // 오류 JSON은 화면에 알리고 attachment 없는 응답을 EXE로 강제 저장하지 않는다.
  const frame = document.createElement('iframe')
  frame.name = `gscode-installer-${crypto.randomUUID()}`
  frame.title = 'GSCode 설치 파일 다운로드'
  frame.hidden = true
  const cleanup = () => {
    window.clearTimeout(expiry)
    frame.remove()
  }
  frame.addEventListener('load', () => {
    const body = frame.contentDocument?.body?.textContent?.trim()
    if (!body) return
    let code = ''
    try {
      code = JSON.parse(body)?.error?.code ?? ''
    } catch {
      /* 파일 대신 잘못된 응답을 받았다. */
    }
    cleanup()
    onTransferError?.(
      code === 'ERR-PLUGIN-03'
        ? '다운로드 주소가 만료되었거나 유효하지 않아요. 다운로드를 다시 눌러 주세요.'
        : '설치 파일 전송을 시작하지 못했어요. 서버의 설치 파일 제공 상태를 확인한 뒤 다시 시도해 주세요.',
    )
  })
  const expiry = window.setTimeout(cleanup, 180000)
  // 티켓도 URL·방문 기록·일반 접근 로그에 남기지 않고 폼 본문으로만 보낸다.
  const form = document.createElement('form')
  form.method = 'POST'
  form.action = downloadUrl
  form.target = frame.name
  form.hidden = true
  const input = document.createElement('input')
  input.type = 'hidden'
  input.name = 'ticket'
  input.value = token
  form.append(input)
  document.body.append(frame, form)
  try {
    form.submit()
  } catch (error) {
    cleanup()
    throw error
  } finally {
    form.remove()
  }
  measure('handed-to-browser', started, performance.now() - started)
  return filename
}

/** GUIDE-05는 로그인한 사용자가 설치 파일을 받는 바이너리 API입니다. */
export async function downloadStarter(
  client: LauncherClient = 'codex',
  includeDocker = false,
): Promise<void> {
  if (client !== 'codex' && client !== 'claude') throw new Error('사용할 AI 도구를 확인해 주세요.')
  const query = new URLSearchParams({ client, includeDocker: String(includeDocker) })
  const response = await authorizedFetch('/api/v1/plugins/gscode/download?' + query.toString())
  if (!response.headers.get('Content-Type')?.includes('application/zip')) {
    throw new Error('설치 파일을 받지 못했어요. 잠시 후 다시 시도해 주세요.')
  }
  const blob = await response.blob()
  const url = URL.createObjectURL(blob)
  try {
    const link = document.createElement('a')
    link.href = url
    const checksum = response.headers.get('X-Content-SHA256') ?? ''
    const prefix = `GSCode-Start-${client === 'claude' ? 'Claude' : 'Codex'}-Windows-`
    link.download = /^[a-f0-9]{64}$/i.test(checksum)
      ? prefix + checksum.slice(0, 8).toLowerCase() + '.zip'
      : prefix + 'latest.zip'
    document.body.append(link)
    link.click()
    link.remove()
  } finally {
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
}
