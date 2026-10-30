<script setup lang="ts">
// 요약 카드(KpiItem)를 한 줄에 나눠 놓는 그리드. 운영 현황과 서비스 상세가 함께 씁니다.
</script>

<template>
  <div class="kpi-strip">
    <slot />
  </div>
</template>

<style scoped>
.kpi-strip {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--x-spacing-md);
}
</style>
