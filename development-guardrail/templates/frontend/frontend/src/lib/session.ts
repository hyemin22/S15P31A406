// 앱 주소의 로그인이 끝나 요청이 401을 받으면 화면을 다시 열어 로그인으로 보냅니다.
// 다시 연 화면은 GSCode 로그인을 거쳐 같은 주소로 돌아옵니다. 로그인 쿠키·토큰은 앱 코드가 다루지 않습니다.
// 앱 안의 파일을 fetch로 읽을 때 응답을 이 함수에 먼저 넘깁니다.

const STORAGE_KEY = 'gscode:relogin-at'
// 이 시간 안에 또 401을 받으면 다시 보내지 않습니다. 로그인해도 401이 계속될 때 화면이 끝없이 새로 고쳐지지 않게 합니다.
const RETRY_WINDOW_MS = 60_000

/** 401이면 로그인으로 다시 보내고 true를 돌려줍니다. 방금 다시 보냈거나 401이 아니면 false입니다. */
export function reloginOnUnauthorized(response: Response): boolean {
  if (response.status !== 401) return false
  const now = Date.now()
  const last = Number(sessionStorage.getItem(STORAGE_KEY) ?? 0)
  if (now - last < RETRY_WINDOW_MS) return false
  sessionStorage.setItem(STORAGE_KEY, String(now))
  window.location.reload()
  return true
}
