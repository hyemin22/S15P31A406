<script setup lang="ts">
// 헤더 로고. GS 심벌(S15P31A406-378)로, public/favicon.svg 안의 그림과 같은 PNG(높이 128px)입니다.
// 공식 CI 심벌의 벡터 원본이 없어 받은 비트맵을 그대로 씁니다. 모양을 직접 그리지 않습니다.
// 배포 포털(deployment/frontend)의 같은 파일을 복사했습니다. 그림을 바꾸면 docs/assets/brand의 원본으로 함께 다시 만듭니다.
import gsSymbol from '@/assets/gs-symbol.png'
</script>

<template>
  <img :src="gsSymbol" alt="" class="gsc-logo" draggable="false" />
</template>

<style scoped>
.gsc-logo {
  object-fit: contain;
}
</style>
