// 앱 썸네일(PROJ-12) 이미지를 받아 <img>에 넣을 주소(blob:)로 바꿉니다.
// 플랫폼 API는 메모리의 Bearer 토큰으로만 부를 수 있어 <img src>에 API 주소를 바로 넣지 못합니다.
// 썸네일 주소에는 버전(v)이 붙어 이미지가 바뀌면 주소도 바뀌므로, 같은 주소는 화면을 옮겨 다녀도 한 번만 받습니다.

import { getBlob } from '@/api/http'

/** 기억해 둘 썸네일 수. 넘으면 가장 오래된 것부터 버립니다. */
const MAX_ENTRIES = 100

const cache = new Map<string, Promise<string>>()

/** 받지 못하면(권한 없음, 지워짐, 네트워크 오류) 거절하고, 다음에 다시 받습니다. */
export function thumbnailObjectUrl(url: string): Promise<string> {
  const cached = cache.get(url)
  if (cached) return cached
  const loading = getBlob(url).then((blob) => URL.createObjectURL(blob))
  loading.catch(() => cache.delete(url))
  cache.set(url, loading)
  while (cache.size > MAX_ENTRIES) {
    const [oldest, objectUrl] = cache.entries().next().value!
    cache.delete(oldest)
    void objectUrl.then(URL.revokeObjectURL, () => {})
  }
  return loading
}

/** 테스트에서 캐시를 비웁니다. */
export function clearThumbnailCache() {
  cache.clear()
}
