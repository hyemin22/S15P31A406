import { createSession } from './session'

// 라우터·업무 API·화면이 같은 메모리 세션을 사용합니다.
let session: ReturnType<typeof createSession> | undefined
export function getSession() {
  return (session ??= createSession(import.meta.env.VITE_AUTH_BASE_URL || ''))
}

export function disposeSession() {
  session?.dispose()
  session = undefined
}

if (import.meta.hot) import.meta.hot.dispose(disposeSession)
