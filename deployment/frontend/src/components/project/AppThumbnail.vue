<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { thumbnailObjectUrl } from '@/lib/thumbnails'

/**
 * 앱 썸네일(16:10). 썸네일이 없거나 받지 못하면(권한 없음 포함) 기본 그림을 보여 줍니다.
 * 앱 스토어 카드, 앱 스토어 「상세」 창, 앱 상세가 함께 씁니다.
 * 이미지는 화면에 보이기 직전에 받습니다(지연 로딩, S15P31A406-602). 앱 스토어 한 쪽의 썸네일 24개를 한꺼번에 요청하지 않게 합니다.
 * 이미지는 토큰을 붙여 스크립트로 받으므로 `<img loading="lazy">`만으로는 요청이 미뤄지지 않아 IntersectionObserver로 미룹니다.
 */
const props = defineProps<{
  /** PROJ-01 · 02의 thumbnailUrl. null이면 기본 그림입니다. */
  url: string | null
  /** 앱 이름. 이미지의 대체 문구로 씁니다. */
  name: string
}>()

/** 화면에 닿기 전에 미리 받기 시작할 거리. 스크롤할 때 기본 그림이 잠깐 보이는 것을 줄입니다. */
const PRELOAD_MARGIN = '200px'

const root = ref<HTMLElement | null>(null)
const src = ref<string | null>(null)
// IntersectionObserver가 없는 환경(테스트 등)에서는 바로 받습니다.
const near = ref(typeof IntersectionObserver === 'undefined')
let observer: IntersectionObserver | undefined
// 늦게 온 이전 이미지가 바뀐 주소의 이미지를 덮지 않게 합니다.
let generation = 0

onMounted(() => {
  if (near.value || !root.value) return
  observer = new IntersectionObserver(
    (entries) => {
      if (!entries.some((entry) => entry.isIntersecting)) return
      near.value = true
      observer?.disconnect()
    },
    { rootMargin: PRELOAD_MARGIN },
  )
  observer.observe(root.value)
})
onBeforeUnmount(() => observer?.disconnect())

watch(
  [() => props.url, near],
  async ([url, shown]) => {
    const version = ++generation
    src.value = null
    if (!url || !shown) return
    try {
      const objectUrl = await thumbnailObjectUrl(url)
      if (version === generation) src.value = objectUrl
    } catch {
      // 기본 그림을 그대로 둡니다.
    }
  },
  { immediate: true },
)
</script>

<template>
  <div ref="root" class="app-thumbnail" data-testid="app-thumbnail">
    <img
      v-if="src"
      :src="src"
      :alt="`${name} 화면`"
      class="app-thumbnail__image"
      loading="lazy"
      decoding="async"
      draggable="false"
    />
    <div v-else class="app-thumbnail__placeholder" data-testid="app-thumbnail-placeholder">
      <x-icon icon="browser" size="xl" />
      <span class="sr-only">{{ name }} 화면 이미지 없음</span>
    </div>
  </div>
</template>

<style scoped>
.app-thumbnail {
  width: 100%;
  aspect-ratio: 16 / 10;
  overflow: hidden;
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.app-thumbnail__image {
  width: 100%;
  height: 100%;
  object-fit: cover;
  object-position: top;
}
.app-thumbnail__placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  color: var(--x-color-fg-hint);
}
</style>
