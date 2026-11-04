import { computed, onBeforeUnmount, onMounted, ref, type Ref } from 'vue'

// 왼쪽 메뉴의 화면 폭 구간(운영 관리와 같음, S15P31A406-497).
// 768px 미만은 위쪽 가로 아이콘 메뉴, 768~1279px는 왼쪽 아이콘 세로 메뉴, 1280px부터 글자 있는 메뉴입니다.
// CSS 미디어 쿼리와 같은 값을 써서, 메뉴 글자가 숨는 폭에서만 메뉴 이름 팝오버를 띄웁니다.
const ICON_ONLY_QUERY = '(max-width: 1279px)'
const VERTICAL_QUERY = '(min-width: 768px)'

function useMediaQuery(query: string): Ref<boolean> {
  const matches = ref(false)
  let media: MediaQueryList | undefined
  const update = () => (matches.value = media?.matches ?? false)
  onMounted(() => {
    // jsdom처럼 matchMedia가 없는 환경에서는 글자가 보이는 넓은 화면으로 봅니다.
    if (typeof window.matchMedia !== 'function') return
    media = window.matchMedia(query)
    update()
    media.addEventListener('change', update)
  })
  onBeforeUnmount(() => media?.removeEventListener('change', update))
  return matches
}

/** 메뉴 글자가 숨는 폭인지, 세로 메뉴인지, 메뉴 이름 팝오버를 띄울 방향(세로 메뉴는 오른쪽, 가로 메뉴는 아래) */
export function useLnbIconOnly() {
  const iconOnly = useMediaQuery(ICON_ONLY_QUERY)
  const vertical = useMediaQuery(VERTICAL_QUERY)
  const popoverDirection = computed(() => (vertical.value ? 'right' : 'bottom'))
  return { iconOnly, vertical, popoverDirection }
}
