// 운영 관리로 옮긴 화면(S15P31A406-267). 운영 관리는 다른 앱이라 라우터 이동이 아니라 주소로 옮겨 갑니다.

/** 운영 관리 주소(VITE_OPS_URL)에 경로를 붙입니다. 주소가 없거나 https가 아니면 null입니다. */
export function opsUrl(
  path: string,
  base: string = import.meta.env.VITE_OPS_URL || '',
): string | null {
  if (!base) return null
  const url = new URL(base)
  if (url.protocol !== 'https:' || url.username || url.password) return null
  return new URL(path, url.origin).toString()
}

/** 라우트 가드에서 부릅니다. 운영 관리 주소가 있으면 그리로 보내고 이동을 멈추며, 없으면 이동을 그대로 둡니다. */
export function moveToOps(
  path: string,
  navigate: (url: string) => void = (url) => window.location.assign(url),
  base?: string,
): boolean {
  const url = opsUrl(path, base)
  if (!url) return true
  navigate(url)
  return false
}
