<script setup lang="ts">
import { computed } from 'vue'
import type { ProjectStop } from '@/api/project'
import { formatDate } from '@/lib/format'
import NoticeBox from '@/components/common/NoticeBox.vue'

const props = defineProps<{
  stop: ProjectStop
}>()

/**
 * 운영 관리가 중단한 앱의 사유와 할 일(S15P31A406-399). 앱 상세(PROJ-02)의 `stop`을 담당자 · 관리자에게만 받습니다.
 * 관리자가 중단한 앱은 고쳐서 확인용 배포를 하면 확인용 주소만 다시 열리고, 공개 요청이 승인되면 다시 운영합니다.
 * 코드를 고치지 않아 공개된 버전과 같은 버전이어도 공개 요청할 수 있습니다(S15P31A406-423).
 * 중단 중에 확인용 배포를 하면 삭제 예정일이 그날부터 90일 뒤로 미뤄집니다.
 * 담당자가 운영 중지(PROJ-16)한 앱과 오래 쓰지 않아 자동으로 중단한 앱은 고칠 문제가 없으므로 다시 배포해 공개 요청하는 할 일만 보여 줍니다
 * (S15P31A406-240, S15P31A406-444). 관리자에게 따로 복구를 요청하는 기능은 없고, 이 공개 요청이 관리자에게 「복구 요청」으로 갑니다.
 */
const title = computed(() => {
  if (props.stop.byOwner) return '운영을 중지한 앱입니다'
  return props.stop.byAdmin
    ? '관리자가 이 앱을 중단했습니다'
    : '오래 쓰지 않아 이 앱을 중단했습니다'
})
/** 관리자나 담당자가 적은 사유가 있으면 보여 줍니다. */
const showReason = computed(() => (props.stop.byAdmin || props.stop.byOwner) && !!props.stop.reason)
</script>

<template>
  <NoticeBox tone="warning" :title="title">
    <p v-if="showReason" class="stopped__reason">
      <span class="hp-fw--medium">{{ stop.byOwner ? '중지 사유' : '중단 사유' }}</span>
      {{ stop.reason }}
    </p>
    <p class="hp-fs--sm">
      {{ formatDate(stop.stoppedAt) }}에 중단했습니다. 공개 주소는 닫혀 있습니다.
    </p>
    <ol class="hp-fs--sm">
      <li v-if="stop.redeployed">확인용 주소에서 고친 화면을 확인합니다.</li>
      <li v-else-if="!stop.byAdmin">
        코드를 고치지 않아도 됩니다. 확인용 배포를 다시 합니다. 확인용 주소만 다시 열립니다.
      </li>
      <li v-else>문제를 고친 뒤 확인용 배포를 합니다. 확인용 주소만 다시 열립니다.</li>
      <li>공개 요청이 승인되면 다시 운영합니다.</li>
    </ol>
    <p v-if="stop.disposeOn" class="hp-fs--sm">
      삭제 예정일 {{ formatDate(stop.disposeOn) }}. 중단 중에 확인용 배포를 하면 그날부터 90일 뒤로
      미뤄집니다.
    </p>
  </NoticeBox>
</template>

<style scoped>
.stopped__reason {
  white-space: pre-line;
  overflow-wrap: anywhere;
}
</style>
