import type { LauncherClient } from './launcher'
import { LAUNCHER_STATUS_PORT } from './launcher'
import { authorizedFetch } from '@/api/http'

export const readinessTools = {
  codexDesktop: 'ChatGPT 앱 (Codex)',
  claudeDesktop: 'Claude 데스크톱',
  git: 'Git',
  wsl: 'WSL2',
  docker: 'Docker CLI',
} as const
export type ReadinessStatus = 'detected' | 'notDetected' | 'unknown'
export type ReadinessReport = {
  checkedAt: string
  tools: Record<keyof typeof readinessTools, ReadinessStatus>
  supportsPlanProgress?: boolean
  identityConnection?: 'connected' | 'failed' | 'unsupported'
}
export const readinessLabels: Record<ReadinessStatus, string> = {
  detected: '설치 확인',
  notDetected: '찾지 못함',
  unknown: '확인하지 못함',
}

export function parseReadinessReport(text: string): ReadinessReport {
  if (text.length > 16384) throw new Error('확인 결과가 너무 큽니다.')
  const input = JSON.parse(text.replace(/^\uFEFF/, ''))
  if (
    !input ||
    ![1, 2].includes(input.schemaVersion) ||
    typeof input.checkedAt !== 'string' ||
    !/^\d{4}-\d{2}-\d{2}T/.test(input.checkedAt) ||
    !Number.isFinite(Date.parse(input.checkedAt)) ||
    !input.tools ||
    typeof input.tools !== 'object'
  )
    throw new Error('설치 확인 결과가 올바르지 않습니다.')
  if (input.supportsPlanProgress !== undefined && typeof input.supportsPlanProgress !== 'boolean')
    throw new Error('진행 상태 지원 정보가 올바르지 않습니다.')
  const tools = {} as ReadinessReport['tools']
  for (const key of Object.keys(readinessTools) as (keyof typeof readinessTools)[]) {
    const value = input.tools[key]
    // 이전 도우미의 응답은 WSL 검사 결과가 없다. 준비 완료로 추정하지 않는다.
    if (key === 'wsl' && value === undefined) {
      tools.wsl = 'unknown'
      continue
    }
    if (value !== 'detected' && value !== 'notDetected' && value !== 'unknown') {
      throw new Error('확인 결과의 항목이 올바르지 않습니다.')
    }
    tools[key] = value
  }
  return {
    checkedAt: new Date(input.checkedAt).toISOString(),
    tools,
    supportsPlanProgress: input.supportsPlanProgress === true,
  }
}

export function readinessPort(): number {
  return LAUNCHER_STATUS_PORT
}

export function readinessLaunchUrl(
  requestId: string,
  client: LauncherClient,
  port: number,
): string {
  if (
    !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(requestId) ||
    !['codex', 'claude'].includes(client) ||
    !Number.isInteger(port) ||
    (port !== LAUNCHER_STATUS_PORT && (port < 49152 || port > 65535))
  )
    throw new Error('설치 확인 요청이 올바르지 않습니다.')
  return (
    'gscode://check?' + new URLSearchParams({ requestId, client, port: String(port) }).toString()
  )
}

/** 사용자 클릭 후에만 loopback을 조회한다. 인증 쿠키·리다이렉트·외부 호스트는 사용하지 않는다. */
export function listenForReadiness(
  requestId: string,
  client: LauncherClient,
  onResult: (report: ReadinessReport) => void,
  onTimeout: () => void,
  port: number,
): () => void {
  readinessLaunchUrl(requestId, client, port)
  const startedAt = Date.now()
  let stopped = false
  let pending: AbortController | undefined
  let retry: number | undefined
  let requestTimeout: number | undefined
  let useIdentityRoute = true
  let identityPending = false
  let identityRequested = false
  const localUrl = `http://127.0.0.1:${port}/check/${requestId}`
  const cancelIdentity = () => {
    if (!identityPending && !identityRequested) return
    identityPending = false
    identityRequested = false
    void fetch(`${localUrl}/identity/cancel`, {
      method: 'POST',
      mode: 'cors',
      credentials: 'omit',
      cache: 'no-store',
      redirect: 'error',
      referrerPolicy: 'no-referrer',
      signal: AbortSignal.timeout(2000),
    }).catch(() => {})
  }
  const close = () => {
    stopped = true
    window.clearTimeout(deadline)
    window.clearTimeout(retry)
    window.clearTimeout(requestTimeout)
    pending?.abort()
    cancelIdentity()
  }
  const deadline = window.setTimeout(() => {
    close()
    onTimeout()
  }, 90000)
  const poll = async () => {
    if (stopped) return
    const controller = new AbortController()
    pending = controller
    requestTimeout = window.setTimeout(() => controller.abort(), 15000)
    try {
      const options: RequestInit = {
        method: 'GET',
        mode: 'cors',
        credentials: 'omit',
        cache: 'no-store',
        redirect: 'error',
        referrerPolicy: 'no-referrer',
        signal: controller.signal,
      }
      identityRequested = useIdentityRoute
      let response = await fetch(localUrl + (useIdentityRoute ? '/identity' : ''), options)
      // 이전 도우미의 읽기 전용 경로는 그대로 지원한다.
      if (useIdentityRoute && [403, 404].includes(response.status)) {
        useIdentityRoute = false
        identityRequested = false
        response = await fetch(localUrl, options)
      }
      if (!response.ok || !response.headers.get('Content-Type')?.includes('application/json'))
        throw new Error('Not ready')
      const text = await response.text()
      if (text.length > 16384) throw new Error('Invalid result')
      const data = JSON.parse(text)
      if (data?.requestId !== requestId || data?.client !== client)
        throw new Error('Unexpected result')
      const report = parseReadinessReport(JSON.stringify(data.report))
      const checkedAt = Date.parse(report.checkedAt)
      if (checkedAt < startedAt - 5000 || checkedAt > Date.now() + 5000)
        throw new Error('Expired result')
      window.clearTimeout(requestTimeout)
      report.identityConnection = 'unsupported'
      if (data.identityConnection) {
        identityPending = true
        report.identityConnection = 'failed'
        requestTimeout = window.setTimeout(() => controller.abort(), 45000)
        try {
          const challenge = data.identityConnection.challenge
          if (typeof challenge !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(challenge))
            throw new Error('Invalid identity challenge')
          const issued = await authorizedFetch('/api/v1/plugins/gscode/identity-tickets', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ requestId, challenge }),
            signal: controller.signal,
          })
          if (!issued.headers.get('Content-Type')?.includes('application/json'))
            throw new Error('Invalid identity ticket')
          const issuedText = await issued.text()
          if (issuedText.length > 4096) throw new Error('Invalid identity ticket')
          const ticket = JSON.parse(issuedText)?.data
          if (
            typeof ticket?.ticket !== 'string' ||
            ticket.ticket.length > 512 ||
            !/^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]{43}$/.test(ticket.ticket) ||
            typeof ticket.expiresAt !== 'string' ||
            !Number.isFinite(Date.parse(ticket.expiresAt)) ||
            Date.parse(ticket.expiresAt) <= Date.now()
          )
            throw new Error('Expired identity ticket')
          if (stopped || controller.signal.aborted) throw new Error('Cancelled')
          const connected = await fetch(`${localUrl}/identity`, {
            ...options,
            method: 'POST',
            body: new URLSearchParams({ ticket: ticket.ticket }),
          })
          if (!connected.ok || !connected.headers.get('Content-Type')?.includes('application/json'))
            throw new Error('Identity connection failed')
          const connectedText = await connected.text()
          if (connectedText.length > 4096) throw new Error('Invalid identity result')
          const acknowledgement = JSON.parse(connectedText)
          if (acknowledgement.requestId !== requestId || acknowledgement.connected !== true)
            throw new Error('Invalid identity result')
          identityPending = false
          identityRequested = false
          report.identityConnection = 'connected'
        } catch {
          // 사용자 연결 실패를 프로그램 설치·확인 실패로 바꾸지 않는다.
          cancelIdentity()
        }
      }
      if (!data.identityConnection) identityRequested = false
      if (!stopped) {
        close()
        onResult(report)
      }
    } catch {
      /* 도우미 실행 승인·기동을 기다리며 제한된 시간 동안 재시도한다. */
    } finally {
      window.clearTimeout(requestTimeout)
      if (!stopped)
        retry = window.setTimeout(() => {
          void poll()
        }, 750)
    }
  }
  retry = window.setTimeout(() => {
    void poll()
  }, 750)
  return close
}
