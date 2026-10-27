<script setup lang="ts">
import { computed, ref } from 'vue'
import { StarIcon } from '@lucide/vue'
import { cn } from '@/lib/utils'
import { useFavorites } from '@/lib/favorites'
import { Button } from '@/components/ui/button'

// 앱 스토어 카드 · 앱 상세 제목 옆 · 앱 보기 머리줄의 즐겨찾기 별표. 누르면 바로 바뀌고, 저장에 실패하면 되돌린 뒤 이유를 알립니다.
const props = defineProps<{
  projectId: number
  name: string
  /** 서버가 알려 준 처음 값(PROJ-01 · 02 `favorite`) */
  favorite: boolean
  size?: 'icon-sm' | 'icon'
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
  <span class="inline-flex shrink-0 items-center">
    <Button
      type="button"
      variant="ghost"
      :size="size ?? 'icon-sm'"
      :aria-label="label"
      :aria-pressed="active"
      :title="error || label"
      :disabled="pending.has(projectId)"
      @click="toggle"
    >
      <StarIcon
        :class="cn(active ? 'fill-warning text-warning' : 'text-muted-foreground')"
        aria-hidden="true"
      />
    </Button>
    <span v-if="error" role="alert" class="sr-only">{{ error }}</span>
  </span>
</template>
