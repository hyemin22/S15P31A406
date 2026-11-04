<script setup lang="ts">
import type { FailedStep, LifecycleEvent, LifecycleEventType } from '@/api/lifecycle'
import { formatMonthDay, formatMonthDayTime } from '@/lib/format'
import LoadingRegion from './skeleton/LoadingRegion.vue'

// 처리 이력(OPS-11) 타임라인. 서비스 상세에서 씁니다.
defineProps<{
  events: LifecycleEvent[]
  error: string | null
  loading: boolean
}>()

const EVENT_LABEL: Record<LifecycleEventType, string> = {
  OWNER_NOTIFIED: '현업자 사용 확인 알림',
  ADMIN_NOTIFIED: '관리자 알림',
  EXTENDED: '사용 기간 연장',
  OWNER_CHANGED: '담당자 변경',
  STOP_STARTED: '중단 시작',
  STOPPED: '중단',
  STOP_FAILED: '중단 실패',
  RESTART_STARTED: '재시작 시작',
  RESTARTED: '재시작',
  RESTART_FAILED: '재시작 실패',
  ARCHIVE_STARTED: '보관 시작',
  ARCHIVED: '보관',
  ARCHIVE_FAILED: '보관 실패',
  RESTORE_STARTED: '백업 복구 시작',
  RESTORED: '백업 복구',
  RESTORE_FAILED: '백업 복구 실패',
  DISPOSE_NOTIFIED: '삭제 예고',
  DISPOSE_STARTED: '삭제 시작',
  DISPOSED: '삭제',
  DISPOSE_FAILED: '삭제 실패',
  PURGED: '최종 정리',
  BACKUP_DELETED: '복구한 중단 백업 삭제',
  EXECUTION_RESUMED: '실행 재개',
  EXECUTION_STOPPED: '실행 정지',
}

const FAILED_STEP_LABEL: Record<FailedStep, string> = {
  CANCEL_REVIEW: '심사 취소',
  QUIESCE: '실행 정지 반영·쓰기 차단',
  PRECHECK: '사전 점검',
  STOP_SERVING: '서빙 전환',
  BACKUP: '백업',
  CONFIRM_TARGET: '자동 중단 대상 확인',
  CHECK_PROMOTION: '공개 승인 전환 확인',
  RESUME_EXECUTION: '실행 재개',
  STARTUP_TIMEOUT: '기동 시간 초과',
  RESUME_SERVING: '서빙 재개',
  DELETE_RESOURCES: '자원 제거',
  REDEPLOY: '재배포',
  DELETE_DATA: '데이터 삭제',
  RESTORE_DATA: '데이터 복구',
  TAG_BACKUP: '백업 표시',
}

function dotClass(type: LifecycleEventType): string {
  if (type.endsWith('_FAILED')) return 'timeline__dot--error'
  if (type.endsWith('_STARTED')) return 'timeline__dot--warning'
  return 'timeline__dot--primary'
}
</script>

<template>
  <p v-if="error" class="x-fc--error" role="alert">{{ error }}</p>
  <ol v-else-if="events.length" class="timeline">
    <li v-for="(event, index) in events" :key="event.eventId" class="timeline__item">
      <span class="timeline__dot" :class="dotClass(event.type)" aria-hidden="true" />
      <span v-if="index < events.length - 1" class="timeline__line" aria-hidden="true" />
      <div>
        <b class="hp-fw--medium">{{ EVENT_LABEL[event.type] }}</b>
        <div class="hp-fs--sm x-fc--secondary">
          {{ formatMonthDayTime(event.createdAt) }} · {{ event.actor?.name ?? '시스템' }}
        </div>
        <div v-if="event.failedStep" class="hp-fs--sm x-fc--error">
          실패 단계: {{ FAILED_STEP_LABEL[event.failedStep] }}
        </div>
        <div v-if="event.detail" class="hp-fs--sm">{{ event.detail }}</div>
        <div v-if="event.backupKey" class="hp-fs--sm x-fc--secondary">
          백업 {{ event.backupKey }}
        </div>
        <div v-if="event.respondUntil" class="hp-fs--sm x-fc--secondary">
          중단 예정일 {{ formatMonthDay(event.respondUntil) }}
        </div>
      </div>
    </li>
  </ol>
  <LoadingRegion v-else-if="loading" label="처리 이력을 불러오는 중">
    <div v-for="row in 3" :key="row" class="timeline__skeleton">
      <x-skeleton shape="circle" width="10px" height="10px" />
      <x-box contents-gap="xsmall">
        <x-skeleton width="96px" height="20px" />
        <x-skeleton width="160px" height="16px" />
      </x-box>
    </div>
  </LoadingRegion>
  <p v-else class="x-fc--secondary">처리 이력이 없습니다.</p>
</template>

<style scoped>
.timeline {
  display: flex;
  flex-direction: column;
}
.timeline__item,
.timeline__skeleton {
  position: relative;
  display: grid;
  grid-template-columns: 16px minmax(0, 1fr);
  gap: var(--x-spacing-md);
}
.timeline__item {
  padding-bottom: var(--x-spacing-lg);
}
.timeline__item:last-child {
  padding-bottom: 0;
}
.timeline__dot {
  position: relative;
  z-index: 1;
  width: 10px;
  height: 10px;
  margin: 6px 0 0 3px;
  border-radius: var(--x-radius-full);
}
.timeline__skeleton :deep(.x-skeleton--circle) {
  margin: 6px 0 0 3px;
}
.timeline__dot--error {
  background: var(--x-color-fg-error);
}
.timeline__dot--warning {
  background: var(--x-color-bg-warning);
}
.timeline__dot--primary {
  background: var(--x-color-bg-primary);
}
.timeline__line {
  position: absolute;
  top: 20px;
  bottom: 0;
  left: 7px;
  width: 2px;
  background: var(--x-color-border-base);
}
</style>
