<script setup lang="ts">
import { computed, ref } from 'vue'
import { useFavorites } from '@/lib/favorites'

// 앱 스토어 카드 · 앱 상세 제목 옆 · 앱 보기 머리줄의 즐겨찾기 별표. 누르면 바로 바뀌고, 저장에 실패하면 되돌린 뒤 이유를 알립니다.
const props = defineProps<{
  projectId: number
  name: string
  /** 서버가 알려 준 처음 값(PROJ-01 · 02 `favorite`) */
  favorite: boolean
  /** 별표 크기. 앱 상세 제목 옆은 medium, 카드 · 머리줄은 small입니다. */
  size?: 'small' | 'medium'
}>()

const { isFavorite, setFavorite, pending } = useFavorites()
const error = ref('')
const active = computed(() => isFavorite(props.projectId, props.favorite))
const label = computed(() =>
  active.value ? `${props.name} 즐겨찾기 해제` : `${props.name} 즐겨찾기에 추가`,
)

async function toggle() {
  error.value = ''
  error.value = (await setFavorite(props.projectId, !active.value, props.favorite)) ?? ''
}
</script>

<template>
  <span class="favorite-toggle">
    <!-- 화면의 값은 즐겨찾기 상태(active)를 따르고, 누르면 toggle이 바로 바꾼 뒤 실패하면 되돌립니다. -->
    <x-toggle-button
      :model-value="active"
      icon="star-01"
      :size="size ?? 'small'"
      :label="label"
      :title="error || label"
      :disabled="pending.has(projectId)"
      @update:model-value="toggle"
    />
    <span v-if="error" role="alert" class="sr-only">{{ error }}</span>
  </span>
</template>

<style scoped>
.favorite-toggle {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
}
</style>
