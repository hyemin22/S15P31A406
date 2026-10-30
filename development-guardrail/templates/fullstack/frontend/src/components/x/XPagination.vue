<script setup lang="ts">
import { computed } from 'vue'
import XIcon from './XIcon.vue'
import { useXId } from './shared'

export interface XPaginationState {
  totalCount: number
  totalPages: number
  /** 1부터 셉니다. */
  pageIndex: number
  pageSize: number
}

const props = withDefaults(
  defineProps<{
    pagination: XPaginationState
    /** 이 저장소 추가: 쪽당 개수 선택지. 주면 오른쪽에 선택 상자를 둡니다. */
    pageSizes?: number[]
  }>(),
  { pageSizes: undefined },
)

const emit = defineEmits<{ move: [page: number]; 'update:pageSize': [size: number] }>()

/** 번호 버튼은 10개씩 묶어 보입니다. */
const GROUP = 10

const lastPage = computed(() => Math.max(1, Math.floor(props.pagination.totalPages) || 0))
const current = computed(() => Math.min(Math.max(1, props.pagination.pageIndex), lastPage.value))
const pages = computed(() => {
  const start = Math.floor((current.value - 1) / GROUP) * GROUP + 1
  const end = Math.min(start + GROUP - 1, lastPage.value)
  return Array.from({ length: end - start + 1 }, (_, index) => start + index)
})

const sizeId = useXId('x-pagination-size')

function move(page: number) {
  const target = Math.min(Math.max(1, page), lastPage.value)
  if (target !== current.value) emit('move', target)
}

function onSizeChange(event: Event) {
  emit('update:pageSize', Number((event.target as HTMLSelectElement).value))
}
</script>

<template>
  <div class="x-pagination" :class="{ 'x-pagination--sized': pageSizes?.length }">
    <nav class="x-pagination__nav" aria-label="페이지 이동">
      <button
        type="button"
        class="x-pagination__button x-pagination__button--arrow"
        aria-label="처음 페이지"
        :disabled="current <= 1"
        @click="move(1)"
      >
        <XIcon icon="chevron-left-double" size="sm" />
      </button>
      <button
        type="button"
        class="x-pagination__button x-pagination__button--arrow"
        aria-label="이전 페이지"
        :disabled="current <= 1"
        @click="move(current - 1)"
      >
        <XIcon icon="chevron-left" size="sm" />
      </button>
      <ul class="x-pagination__pages">
        <li v-for="page in pages" :key="page">
          <button
            type="button"
            class="x-pagination__button"
            :class="{ 'x-pagination__button--current': page === current }"
            :aria-current="page === current ? 'page' : undefined"
            :aria-label="`${page}페이지`"
            @click="move(page)"
          >
            {{ page }}
          </button>
        </li>
      </ul>
      <button
        type="button"
        class="x-pagination__button x-pagination__button--arrow"
        aria-label="다음 페이지"
        :disabled="current >= lastPage"
        @click="move(current + 1)"
      >
        <XIcon icon="chevron-right" size="sm" />
      </button>
      <button
        type="button"
        class="x-pagination__button x-pagination__button--arrow"
        aria-label="마지막 페이지"
        :disabled="current >= lastPage"
        @click="move(lastPage)"
      >
        <XIcon icon="chevron-right-double" size="sm" />
      </button>
    </nav>
    <div v-if="pageSizes?.length" class="x-pagination__size">
      <label :for="sizeId" class="sr-only">쪽당 개수</label>
      <span class="x-pagination__select">
        <select :id="sizeId" :value="pagination.pageSize" @change="onSizeChange">
          <option v-for="size in pageSizes" :key="size" :value="size">{{ size }}개씩</option>
        </select>
        <XIcon icon="chevron-down" size="sm" />
      </span>
    </div>
  </div>
</template>

<style>
.x-pagination {
  display: flex;
  justify-content: center;
  min-width: 0;
}
.x-pagination--sized {
  display: grid;
  grid-template-columns: 1fr auto 1fr;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.x-pagination--sized .x-pagination__nav {
  grid-column: 2;
}
.x-pagination__nav,
.x-pagination__pages {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: var(--x-spacing-2xs);
}
.x-pagination__button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: var(--x-size-base-sm-md);
  height: var(--x-size-base-sm-md);
  padding: 0 var(--x-spacing-xs);
  border: 0;
  border-radius: var(--x-radius-sm);
  background: transparent;
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  font-weight: 500;
  line-height: 20px;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition:
    background-color 0.15s,
    color 0.15s;
}
.x-pagination__button:hover:not(:disabled, .x-pagination__button--current) {
  background: var(--x-color-bg-hover);
  color: var(--x-color-fg-base);
}
.x-pagination__button:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-pagination__button--arrow {
  color: var(--x-color-fg-neutral-bold);
}
.x-pagination__button:disabled {
  color: var(--x-color-fg-neutral-disabled);
  cursor: not-allowed;
}
.x-pagination__button--current {
  background: var(--x-color-bg-primary);
  color: var(--x-color-fg-primary-invert);
  font-weight: 600;
  cursor: default;
}
.x-pagination__size {
  grid-column: 3;
  justify-self: end;
}
.x-pagination__select {
  position: relative;
  display: inline-flex;
  align-items: center;
  color: var(--x-color-fg-neutral);
}
.x-pagination__select select {
  height: var(--x-size-base-sm-md);
  padding: 0 var(--x-spacing-3xl) 0 var(--x-spacing-sm);
  border: 0;
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-base);
  box-shadow: inset 0 0 0 var(--x-border-width-md) var(--x-color-border-base);
  color: var(--x-color-fg-base);
  font-size: 13px;
  appearance: none;
  cursor: pointer;
}
.x-pagination__select select:hover {
  box-shadow: inset 0 0 0 var(--x-border-width-md) var(--x-color-border-hover);
}
.x-pagination__select select:focus-visible {
  outline: none;
  box-shadow:
    inset 0 0 0 var(--x-border-width-md) var(--x-color-border-primary),
    0 0 0 3px var(--x-color-effect-focus-primary);
}
.x-pagination__select .x-icon {
  position: absolute;
  right: var(--x-spacing-sm);
  pointer-events: none;
}
</style>
