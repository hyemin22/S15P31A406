// 화면에서 처리되지 않은 오류를 자기 앱 백엔드(/api/client-errors)로 보냅니다.
// 백엔드가 source=FE로 기록하면 운영 관리 오류 탭에서 볼 수 있습니다(가드레일 규칙 G-12).
// 오류 전송은 화면 동작을 막지 않습니다. 보내지 못해도 조용히 넘어갑니다.

import type { App } from 'vue'

const ENDPOINT = '/api/client-errors'
const MAX_MESSAGE_LENGTH = 500
const MAX_STACK_LENGTH = 4000
// 한 번 연 화면에서 보내는 최대 건수입니다. 같은 오류가 반복돼도 로그가 쏟아지지 않게 합니다.
const MAX_REPORTS_PER_PAGE = 10

export interface ClientErrorReport {
  message: string
  stack?: string
  // 쿼리와 해시에는 검색어·개인정보가 들어갈 수 있어 경로만 보냅니다.
  page: string
}

export type ClientErrorReporter = (error: unknown) => void

export function toClientErrorReport(error: unknown, page: string): ClientErrorReport {
  const message = String(error).slice(0, MAX_MESSAGE_LENGTH)
  const stack = error instanceof Error ? error.stack?.slice(0, MAX_STACK_LENGTH) : undefined
  return { message, stack, page }
}

// 문자열 본문은 text/plain으로 갑니다. 브라우저가 application/json Blob의 sendBeacon을 막을 수 있어 문자열로 보냅니다.
function sendBeacon(body: string): void {
  if (typeof navigator.sendBeacon !== 'function') return
  navigator.sendBeacon(ENDPOINT, body)
}

export function createClientErrorReporter(
  send: (body: string) => void = sendBeacon,
): ClientErrorReporter {
  let sent = 0
  return (error) => {
    if (sent >= MAX_REPORTS_PER_PAGE) return
    sent += 1
    try {
      send(JSON.stringify(toClientErrorReport(error, window.location.pathname)))
    } catch {
      // 오류 수집이 실패해도 화면은 그대로 동작해야 하므로 무시합니다.
    }
  }
}

// Vue 컴포넌트 오류와 브라우저 전역 오류를 한 번만 등록합니다. 등록을 푸는 함수를 돌려줍니다.
export function installClientErrorReporting(
  app: App,
  report: ClientErrorReporter = createClientErrorReporter(),
): () => void {
  const previousHandler = app.config.errorHandler
  app.config.errorHandler = (error, instance, info) => {
    report(error)
    if (previousHandler) {
      previousHandler(error, instance, info)
    } else {
      // 처리기를 등록하면 Vue가 콘솔에 남기지 않으므로 기본 동작처럼 개발자 도구에 남깁니다.
      console.error(error)
    }
  }

  // 다른 출처 스크립트의 오류는 event.error 없이 "Script error." 메시지만 옵니다.
  const onError = (event: ErrorEvent) => report(event.error ?? event.message)
  const onUnhandledRejection = (event: PromiseRejectionEvent) => report(event.reason)
  window.addEventListener('error', onError)
  window.addEventListener('unhandledrejection', onUnhandledRejection)

  return () => {
    app.config.errorHandler = previousHandler
    window.removeEventListener('error', onError)
    window.removeEventListener('unhandledrejection', onUnhandledRejection)
  }
}
