import type { LauncherClient } from './launcher'
import { readinessLaunchUrl } from './readiness'

export const launchProgressLabels = {
  cancelled: '준비를 취소했어요.',
  preparing: '설치 확인 중',
  plugins: 'GSCode 플러그인 준비 중',
  checking: 'GSCode 연결 확인 중',
  connecting: '열린 로그인 창에서 인증과 연결 동의를 완료해 주세요.',
  opening: '앱 열기 요청 중',
  requested: '앱 열기를 요청했어요. 열린 앱에서 준비된 문구를 전송해 주세요.',
  failed: '준비하지 못했어요. 도우미 안내창의 원인을 확인한 뒤 다시 시도해 주세요.',
  startFailed:
    '시작 도우미에서 준비 작업을 실행하지 못했어요. PC의 실행 권한을 확인하거나 설치 파일을 다시 실행해 주세요.',
  busy: '이미 이 작업을 준비 중이에요. 열린 로그인 창이나 GSCode 안내창을 확인해 주세요.',
} as const
export type LaunchState = keyof typeof launchProgressLabels

export function listenForLaunchProgress(
  requestId: string,
  client: LauncherClient,
  port: number,
  onState: (state: LaunchState) => void,
  onTimeout: () => void,
  resume = false,
): () => void {
  readinessLaunchUrl(requestId, client, port)
  const startedAt = Date.now()
  let stopped = false
  let pending: AbortController | undefined
  let retry: ReturnType<typeof setTimeout> | undefined
  const stop = () => {
    stopped = true
    clearTimeout(deadline)
    clearTimeout(startupDeadline)
    clearTimeout(retry)
    pending?.abort()
  }
  const deadline = setTimeout(() => {
    stop()
    onTimeout()
  }, 600000)
  const startupDeadline = setTimeout(() => {
    stop()
    onTimeout()
  }, 60000)
  async function poll() {
    if (stopped) return
    const controller = new AbortController()
    pending = controller
    const timeout = setTimeout(() => controller.abort(), 10000)
    try {
      const response = await fetch(`http://127.0.0.1:${port}/check/${requestId}`, {
        credentials: 'omit',
        redirect: 'error',
        referrerPolicy: 'no-referrer',
        cache: 'no-store',
        mode: 'cors',
        signal: controller.signal,
      })
      if (!response.ok || !response.headers.get('Content-Type')?.includes('application/json'))
        throw new Error('Not ready')
      const text = await response.text()
      if (text.length > 2048) throw new Error('Invalid status')
      const data = JSON.parse(text)
      const updatedAt = Date.parse(data.updatedAt)
      if (
        data.requestId !== requestId ||
        data.client !== client ||
        !Object.prototype.hasOwnProperty.call(launchProgressLabels, data.state) ||
        !Number.isFinite(updatedAt) ||
        updatedAt < startedAt - (resume ? 600000 : 5000) ||
        updatedAt > Date.now() + 5000
      )
        throw new Error('Unexpected status')
      if (!stopped) {
        clearTimeout(startupDeadline)
        if (['requested', 'failed', 'startFailed', 'busy', 'cancelled'].includes(data.state)) stop()
        onState(data.state)
      }
    } catch {
      /* 도우미 승인과 시작을 기다린다. */
    } finally {
      clearTimeout(timeout)
      if (!stopped) retry = setTimeout(() => void poll(), 750)
    }
  }
  retry = setTimeout(() => void poll(), 750)
  return stop
}
