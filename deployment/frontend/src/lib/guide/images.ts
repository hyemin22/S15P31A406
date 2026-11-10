// 가이드 캡처(src/assets/guide/*.webp)의 주소. 빌드하면 파일 이름에 해시가 붙습니다.
const files = import.meta.glob<string>('/src/assets/guide/*.webp', {
  eager: true,
  import: 'default',
})

const byName = new Map(
  Object.entries(files).map(([path, url]) => [path.slice(path.lastIndexOf('/') + 1), url]),
)

/** 가이드 데이터의 이미지 파일 이름(예: dev-deploy-1.webp)으로 주소를 찾습니다. 없으면 undefined입니다. */
export function guideImageUrl(name: string): string | undefined {
  return byName.get(name)
}

export function guideImageNames(): string[] {
  return [...byName.keys()]
}
