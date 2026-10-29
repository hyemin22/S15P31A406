<script setup lang="ts">
import type { FailedStep, LifecycleEvent, LifecycleEventType } from '@/api/lifecycle'
import { formatMonthDay, formatMonthDayTime } from '@/lib/format'
import { cn } from '@/lib/utils'
import { Skeleton } from '@/components/ui/skeleton'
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
  DISPOSE_NOTIFIED: '비활성화 예고',
  DISPOSE_STARTED: '비활성화 시작',
  DISPOSED: '비활성화',
  DISPOSE_FAILED: '비활성화 실패',
  PURGED: '최종 정리',
}

const FAILED_STEP_LABEL: Record<FailedStep, string> = {
  CANCEL_REVIEW: '심사 취소',
  PRECHECK: '사전 점검',
  STOP_SERVING: '서빙 전환',
  BACKUP: '백업',
  CONFIRM_TARGET: '자동 중단 대상 확인',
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
  if (type.endsWith('_FAILED')) return 'bg-danger'
  if (type.endsWith('_STARTED')) return 'bg-warning'
  return 'bg-primary'
}
</script>

<template>
  <p v-if="error" class="text-danger" role="alert">{{ error }}</p>
  <ol v-else-if="events.length" class="flex flex-col">
    <li
      v-for="(event, index) in events"
      :key="event.eventId"
      class="relative grid grid-cols-[16px_minmax(0,1fr)] gap-3 pb-4 last:pb-0"
    >
      <span
        :class="cn('relative z-10 mt-1.5 ml-[3px] size-2.5 rounded-full', dotClass(event.type))"
        aria-hidden="true"
      />
      <span
        v-if="index < events.length - 1"
        class="absolute top-5 bottom-0 left-[7px] w-0.5 bg-border"
        aria-hidden="true"
      />
      <div>
        <b class="font-medium">{{ EVENT_LABEL[event.type] }}</b>
        <div class="text-caption text-muted-foreground">
          {{ formatMonthDayTime(event.createdAt) }} · {{ event.actor?.name ?? '시스템' }}
        </div>
        <div v-if="event.failedStep" class="text-caption text-danger">
          실패 단계: {{ FAILED_STEP_LABEL[event.failedStep] }}
        </div>
        <div v-if="event.detail" class="text-caption">{{ event.detail }}</div>
        <div v-if="event.backupKey" class="font-mono text-caption text-muted-foreground">
          백업 {{ event.backupKey }}
        </div>
        <div v-if="event.respondUntil" class="text-caption text-muted-foreground">
          응답 기한 {{ formatMonthDay(event.respondUntil) }}
        </div>
      </div>
    </li>
  </ol>
  <LoadingRegion v-else-if="loading" label="처리 이력을 불러오는 중" class="gap-4">
    <div v-for="row in 3" :key="row" class="grid grid-cols-[16px_minmax(0,1fr)] gap-3">
      <Skeleton class="mt-1.5 ml-[3px] size-2.5 rounded-full" />
      <div class="flex flex-col gap-1.5">
        <Skeleton class="h-5 w-24" />
        <Skeleton class="h-4 w-40" />
      </div>
    </div>
  </LoadingRegion>
  <p v-else class="text-muted-foreground">처리 이력이 없습니다.</p>
</template>
