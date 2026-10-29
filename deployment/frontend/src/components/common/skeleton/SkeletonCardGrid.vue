<script setup lang="ts">
// 앱 카드 그리드 스켈레톤: 대표 이미지, 이름, 설명 두 줄, 버튼
withDefaults(defineProps<{ count?: number }>(), { count: 6 })
</script>

<template>
  <ul class="skeleton-card-grid">
    <li v-for="card in count" :key="card">
      <x-card class="skeleton-card-grid__card">
        <x-skeleton class="skeleton-card-grid__image" height="auto" />
        <x-box auto-layout="row" justify="between" align="center" contents-gap="small">
          <x-skeleton width="128px" height="20px" />
          <x-skeleton width="56px" height="20px" />
        </x-box>
        <x-skeleton />
        <x-skeleton width="67%" />
        <x-box auto-layout="row" justify="end" contents-gap="small">
          <x-skeleton width="56px" height="28px" />
          <x-skeleton width="56px" height="28px" />
        </x-box>
      </x-card>
    </li>
  </ul>
</template>

<style scoped>
.skeleton-card-grid {
  display: grid;
  gap: var(--x-spacing-md);
}
@media (min-width: 640px) {
  .skeleton-card-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (min-width: 1280px) {
  .skeleton-card-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
.skeleton-card-grid__card {
  height: 100%;
  gap: var(--x-spacing-md);
}
.skeleton-card-grid__image {
  aspect-ratio: 16 / 9;
  border-radius: var(--x-radius-lg);
}
</style>
