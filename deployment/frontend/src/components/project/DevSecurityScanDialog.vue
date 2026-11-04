<script setup lang="ts">
import { computed, ref } from 'vue'
import type { TrivyStatus } from '@/api/approval'
import { ApiError } from '@/api/http'
import { getDevSecurityScan, type DevSecurityScan } from '@/api/securityScan'
import type { StatusTone } from '@/components/common/StatusBadge.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import NoticeBox from '@/components/common/NoticeBox.vue'
import TrivyResultDetails from '@/components/approval/TrivyResultDetails.vue'

/**
 * 확인용 배포 빌드의 보안 검사(Trivy) 결과(DEP-17)를 창으로 보여 줍니다. 결과는 Jenkins 빌드 로그에 남은 것을 배포 플랫폼이 읽어 줍니다.
 * 창을 열 때마다 새로 받습니다. 창을 여는 버튼은 trigger 슬롯에 넣습니다.
 * 고칠 버전이 있는 Critical · High(실패 기준)는 확인용 배포를 막으므로 빨간 안내 상자와 표의 「실패 기준」 배지로 보여 줍니다.
 */
const props = defineProps<{
  deploymentId: string
}>()

const STATUS: Record<TrivyStatus, { tone: StatusTone; label: string }> = {
  PASS: { tone: 'success', label: '취약점 없음' },
  WARN: { tone: 'warning', label: '경고' },
  FAIL: { tone: 'danger', label: '실패 기준 해당' },
  ERROR: { tone: 'danger', label: '검사하지 못함' },
}

const open = ref(false)
const loading = ref(false)
const error = ref('')
const scan = ref<DevSecurityScan | null>(null)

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
  loading.value = true
  error.value = ''
  try {
    scan.value = await getDevSecurityScan(props.deploymentId)
  } catch (cause) {
    scan.value = null
    error.value =
      cause instanceof ApiError
        ? cause.message
        : '보안 검사 결과를 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    loading.value = false
  }
}

/** 창을 열 때마다 결과를 새로 받습니다. */
function show() {
  open.value = true
  void load()
}
</script>

<template>
  <!-- 창을 여는 버튼(trigger 슬롯)을 누르면 엽니다. 감싼 요소는 배치에 끼어들지 않습니다. -->
  <span class="dev-scan-trigger" @click="show">
    <slot name="trigger" />
  </span>
  <x-modal v-model:open="open" size="large" title="보안 검사(Trivy)">
    <div class="dev-scan" data-testid="dev-security-scan">
      <div class="dev-scan__head">
        <p class="x-fc--tertiary hp-fs--sm">
          확인용 배포 빌드에서 의존성과 이미지의 알려진 취약점을 검사한 결과입니다.
        </p>
        <StatusBadge v-if="badge && !loading" :tone="badge.tone">{{ badge.label }}</StatusBadge>
      </div>

      <p v-if="loading" role="status" class="x-fc--secondary hp-fs--sm">
        보안 검사 결과를 불러오는 중입니다.
      </p>
      <div v-else-if="error" class="dev-scan__error">
        <p role="alert" class="x-fc--error hp-fs--sm">{{ error }}</p>
        <x-button size="small" text="다시 시도" @click="load" />
      </div>

      <template v-else-if="scan">
        <NoticeBox v-if="scan.state === 'RUNNING'" title="아직 빌드 중입니다">
          <p class="hp-fs--sm">
            보안 검사는 마지막 단계입니다. 빌드가 끝나면 결과를 볼 수 있습니다.
          </p>
        </NoticeBox>
        <NoticeBox v-else-if="scan.state === 'NOT_RUN'" title="보안 검사를 하지 않았습니다">
          <p class="hp-fs--sm">
            보안 검사 전에 빌드가 멈췄습니다. 앞 단계의 오류를 고쳐 다시 배포하면 검사합니다.
          </p>
        </NoticeBox>
        <NoticeBox v-else-if="scan.state === 'UNAVAILABLE'" title="결과를 찾지 못했습니다">
          <p class="hp-fs--sm">
            빌드 로그에 보안 검사 결과가 남아 있지 않습니다. 이 기능이 생기기 전의 빌드이거나 중간에
            멈춘 빌드입니다. 다시 배포하면 결과를 볼 수 있습니다.
          </p>
        </NoticeBox>

        <template v-else-if="result?.status === 'ERROR'">
          <NoticeBox tone="error" title="보안 검사를 하지 못했습니다">
            <p class="hp-fs--sm">{{ result.error ?? '검사 중 오류가 났습니다.' }}</p>
            <p class="hp-fs--sm">
              앱 코드 문제가 아닙니다. 잠시 뒤 다시 배포하고, 계속되면 플랫폼 관리자에게 문의해
              주세요.
            </p>
          </NoticeBox>
        </template>

        <template v-else-if="result">
          <NoticeBox
            v-if="result.status === 'FAIL'"
            tone="error"
            :title="`실패 기준에 해당하는 취약점 ${blockingCount}건`"
            data-testid="dev-scan-blocking-notice"
          >
            <p class="hp-fs--sm">
              고칠 버전이 있는 Critical · High 취약점이라 확인용 배포가 실패했습니다. 표의 고칠 버전
              이상으로 의존성을 올린 뒤 다시 배포해 주세요. 기반 이미지의 OS 패키지 취약점이면
              플랫폼 관리자에게 기반 이미지 갱신을 요청해 주세요.
            </p>
          </NoticeBox>
          <p v-else-if="result.status === 'WARN'" class="x-fc--secondary hp-fs--sm">
            배포를 막지 않는 경고(Medium 이하 또는 고칠 버전이 없는 취약점)만 있습니다. 공개 심사 때
            승인자가 함께 봅니다.
          </p>
          <p v-else class="x-fc--secondary hp-fs--sm">알려진 취약점이 없습니다.</p>

          <TrivyResultDetails :result="result" />
        </template>
      </template>
    </div>
    <template #action>
      <x-button
        v-if="scan?.state === 'RUNNING' && !loading"
        size="small"
        icon="refresh-cw-01"
        text="새로 고침"
        @click="load"
      />
      <x-button size="small" text="닫기" @click="open = false" />
    </template>
  </x-modal>
</template>

<style scoped>
.dev-scan-trigger {
  display: contents;
}
.dev-scan {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
  min-width: 0;
}
.dev-scan__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.dev-scan__error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
</style>
