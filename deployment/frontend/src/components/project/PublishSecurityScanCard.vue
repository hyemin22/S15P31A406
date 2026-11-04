<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { TrivyStatus } from '@/api/approval'
import { ApiError } from '@/api/http'
import { getPublishSecurityScan, type PublishSecurityScan } from '@/api/securityScan'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'
import TrivyResultDetails from '@/components/approval/TrivyResultDetails.vue'

/**
 * 공개 요청 때 다시 돌린 보안 검사(Trivy) 결과(DEP-18)를 요청자에게 보여 줍니다. 승인자가 심사에 쓰는 결과와 같습니다.
 * 결과는 공개 요청을 막지 않고 승인자가 판단하므로, 실패 기준에 해당해도 「승인자가 함께 볼 항목」으로 안내합니다.
 * 검사 중이면 몇 초마다 다시 읽고, 볼 수 없는 사람(ERR-COMMON-03)에게는 카드를 그리지 않습니다.
 */
const props = defineProps<{
  publishRequestId: number
}>()

/** 검사 중일 때 다시 읽는 간격입니다. 승인 상세와 같습니다. */
const POLL_MS = 10000

const STATUS: Record<TrivyStatus, { tone: StatusTone; label: string }> = {
  PASS: { tone: 'success', label: '취약점 없음' },
  WARN: { tone: 'warning', label: '경고' },
  FAIL: { tone: 'danger', label: '실패 기준 해당' },
  ERROR: { tone: 'danger', label: '검사하지 못함' },
}

const scan = ref<PublishSecurityScan | null>(null)
const error = ref('')
const hidden = ref(false)
let pollTimer: ReturnType<typeof setTimeout> | null = null

const result = computed(() => scan.value?.result ?? null)
const badge = computed(() =>
  result.value
    ? STATUS[result.value.status]
    : scan.value?.state === 'RUNNING'
      ? { tone: 'info' as StatusTone, label: '검사 중' }
      : null,
)
const blockingCount = computed(
  () => result.value?.findings.filter((finding) => finding.blocking).length ?? 0,
)

async function load() {
  pollTimer = null
  try {
    scan.value = await getPublishSecurityScan(props.publishRequestId)
    error.value = ''
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 403) {
      hidden.value = true
      return
    }
    error.value =
      cause instanceof ApiError
        ? cause.message
        : '보안 검사 결과를 불러오지 못했습니다. 다시 시도해 주세요.'
  }
  if (scan.value?.state === 'RUNNING') {
    pollTimer = setTimeout(load, POLL_MS)
  }
}

onMounted(load)
onBeforeUnmount(() => {
  if (pollTimer) clearTimeout(pollTimer)
})
</script>

<template>
  <SectionCard v-if="!hidden" title="보안 검사(Trivy)" data-testid="publish-security-scan">
    <template #actions>
      <StatusBadge v-if="badge" :tone="badge.tone">{{ badge.label }}</StatusBadge>
    </template>

    <div v-if="error" class="publish-scan__error">
      <p role="alert" class="x-fc--error hp-fs--sm">{{ error }}</p>
      <x-button size="small" text="다시 시도" @click="load" />
    </div>

    <p v-else-if="!scan" role="status" class="x-fc--secondary hp-fs--sm">
      보안 검사 결과를 불러오는 중입니다.
    </p>

    <NoticeBox v-else-if="scan.state === 'RUNNING'" title="취약점을 검사하는 중입니다">
      <p class="hp-fs--sm">
        공개할 버전과 의존성을 지금 기준의 취약점 DB로 다시 검사합니다. 보통 몇 분 걸리고, 결과는
        승인자도 함께 봅니다.
      </p>
    </NoticeBox>

    <p v-else-if="!result" class="x-fc--secondary hp-fs--sm">보안 검사 결과가 없는 요청입니다.</p>

    <NoticeBox v-else-if="result.status === 'ERROR'" title="보안 검사를 하지 못했습니다">
      <p class="hp-fs--sm">{{ result.error ?? '검사 중 오류가 났습니다.' }}</p>
      <p class="hp-fs--sm">시스템 문제라 승인자가 다시 검사합니다. 따로 하실 일은 없습니다.</p>
    </NoticeBox>

    <template v-else>
      <NoticeBox
        v-if="result.status === 'FAIL'"
        tone="warning"
        :title="`승인자가 함께 볼 취약점 ${blockingCount}건`"
        data-testid="publish-scan-blocking-notice"
      >
        <p class="hp-fs--sm">
          공개 요청은 접수되었습니다. 확인용 배포 뒤 새로 알려진, 고칠 버전이 있는 Critical · High
          취약점이라 승인자가 보완을 요청할 수 있습니다. 먼저 고치려면 요청을 취소하고 의존성을 고칠
          버전 이상으로 올린 뒤 확인용 배포부터 다시 해 주세요.
        </p>
      </NoticeBox>
      <p v-else-if="result.status === 'WARN'" class="x-fc--secondary hp-fs--sm">
        실패 기준에 해당하는 취약점은 없고, 경고(Medium 이하 또는 고칠 버전이 없는 취약점)만
        있습니다.
      </p>
      <p v-else class="x-fc--secondary hp-fs--sm">알려진 취약점이 없습니다.</p>

      <TrivyResultDetails :result="result" />
    </template>
  </SectionCard>
</template>

<style scoped>
.publish-scan__error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
</style>
