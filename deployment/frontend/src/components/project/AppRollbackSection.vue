<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  getRollbackVersions,
  requestRollback,
  type Rollback,
  type RollbackStep,
  type RollbackVersion,
  type RollbackVersions,
} from '@/api/rollback'
import { ApiError } from '@/api/http'
import type { ProjectDetail } from '@/api/project'
import { formatDate, formatDateTime } from '@/lib/format'
import { useStatusPolling } from '@/lib/useStatusPolling'
import type { XTableColumn } from '@/components/x'

/**
 * 앱 상세의 「이전 버전으로 되돌리기」(DEP-12 · 13, S15P31A406-56 · 351).
 * 운영 중인 앱의 공개 주소를 이전에 승인된 버전(최근 5개)으로 되돌립니다. 담당 현업자와 관리자가 합니다.
 * 앱 DB를 쓰는 앱은 그 버전이 쓰던 공개 DB 백업으로 함께 되돌리므로, 그 뒤 데이터가 사라진다는 확인을 받습니다(ADR 0035 6절).
 * 진행 중이면 상태를 다시 읽고, 끝나면 앱을 다시 불러옵니다. 실제 권한과 조건은 서버가 다시 확인합니다.
 */
const props = defineProps<{
  project: ProjectDetail
}>()

const emit = defineEmits<{
  /** 롤백이 끝나 공개 버전이 바뀌었을 수 있으니 앱을 다시 불러옵니다. */
  changed: []
}>()

const STEP_LABELS: Record<RollbackStep, string> = {
  RESERVE_SPACE: '앱 DB 공간 확보',
  LOCK_WRITES: '공개 DB 쓰기 잠금',
  RESTORE: 'DB 백업 복원',
  DEPLOY: '이전 버전 띄우기',
  SWITCH_ROUTE: '공개 주소 전환',
  UNLOCK_WRITES: '쓰기 잠금 해제',
}

const state = ref<RollbackVersions | null>(null)
const loadError = ref('')
const target = ref<RollbackVersion | null>(null)
const confirmOpen = ref(false)
const dataLossConfirmed = ref(false)
const submitting = ref(false)
const submitError = ref('')

const rollback = computed<Rollback | null>(() => state.value?.rollback ?? null)
const inProgress = computed(() => rollback.value?.status === 'IN_PROGRESS')
/** 마지막 롤백이 되돌린 버전의 승인일입니다. 목록에 없으면(지금 공개 버전) null입니다. */
const rollbackVersionLabel = computed(() => {
  const version = state.value?.versions.find(
    (item) => item.publishRequestId === rollback.value?.publishRequestId,
  )
  return version ? `${formatDate(version.approvedAt)} 승인 버전` : '이전 버전'
})

const columns = computed<XTableColumn[]>(() => [
  { key: 'approvedAt', label: '승인일', width: '120px', nowrap: true },
  { key: 'changeLog', label: '변경 내용' },
  ...(state.value?.appDatabase
    ? [{ key: 'backupCreatedAt', label: 'DB 백업', width: '120px', nowrap: true }]
    : []),
  { key: 'action', label: '', width: '120px', align: 'right' as const },
])
const versionKey = (row: RollbackVersion) => row.publishRequestId

function digestOf(imageName: string): string {
  const digest = imageName.split('@')[1]
  return digest ? digest.slice(0, 19) : imageName
}

function messageOf(error: unknown, fallback: string): string {
  return error instanceof ApiError ? error.message : fallback
}

async function load() {
  loadError.value = ''
  try {
    const before = rollback.value
    state.value = await getRollbackVersions(props.project.projectId)
    const after = state.value.rollback
    // 지켜보던 롤백이 끝났으면 공개 버전이 바뀌었을 수 있습니다.
    if (
      before?.status === 'IN_PROGRESS' &&
      after?.rollbackId === before.rollbackId &&
      after.status !== 'IN_PROGRESS'
    ) {
      emit('changed')
    }
  } catch (error) {
    loadError.value = messageOf(error, '버전 목록을 불러오지 못했습니다. 다시 시도해 주세요.')
  }
}

function openConfirm(version: RollbackVersion) {
  target.value = version
  dataLossConfirmed.value = false
  submitError.value = ''
  confirmOpen.value = true
}

/** DEP-13으로 롤백을 시작합니다. 실패하면 창을 닫지 않고 이유를 보여 줍니다. */
async function submit() {
  if (!target.value || submitting.value) return
  submitting.value = true
  submitError.value = ''
  try {
    const started = await requestRollback(
      props.project.projectId,
      target.value.publishRequestId,
      !!state.value?.appDatabase && dataLossConfirmed.value,
    )
    if (state.value) state.value = { ...state.value, rollback: started }
    confirmOpen.value = false
    void load()
  } catch (error) {
    submitError.value = messageOf(error, '되돌리기를 시작하지 못했습니다. 다시 시도해 주세요.')
  } finally {
    submitting.value = false
  }
}

useStatusPolling(
  () => (inProgress.value ? `${rollback.value?.rollbackId}:${rollback.value?.step}` : null),
  load,
)

watch(
  () => props.project.projectId,
  () => {
    state.value = null
    void load()
  },
)

onMounted(load)
</script>

<template>
  <x-page-contents>
    <x-box title="이전 버전으로 되돌리기" contents-gap="medium">
      <p v-if="loadError" role="alert" class="x-fc--error">{{ loadError }}</p>
      <p v-else-if="!state" role="status" class="x-fc--secondary hp-fs--sm">
        버전 목록을 불러오는 중입니다.
      </p>

      <template v-else>
        <p class="x-fc--secondary hp-fs--sm">
          공개 주소를 이전에 승인된 버전으로 되돌립니다. 되돌릴 버전을 새로 띄운 뒤 주소를 바꾸므로
          그동안 지금 버전이 계속 응답합니다.
          <template v-if="state.appDatabase">
            앱 DB를 쓰는 앱이라 그 버전이 쓰던 공개 DB 백업으로 함께 되돌립니다.
          </template>
        </p>

        <div
          v-if="rollback && inProgress"
          role="status"
          class="rollback__notice hp-fs--sm"
          data-testid="rollback-progress"
        >
          <x-status-badge color="info" size="small" text="되돌리는 중" />
          <span
            >{{ rollbackVersionLabel }}으로 되돌리고 있습니다 ·
            {{ STEP_LABELS[rollback.step] }}</span
          >
          <span v-if="rollback.restoresDatabase" class="x-fc--secondary">
            그동안 공개 앱은 읽기만 됩니다.
          </span>
        </div>
        <div
          v-else-if="rollback?.status === 'FAILED'"
          role="alert"
          class="rollback__notice hp-fs--sm"
          data-testid="rollback-failed"
        >
          <x-status-badge color="error" size="small" text="되돌리지 못함" />
          <span class="x-fc--secondary">{{ formatDateTime(rollback.requestedAt) }} 요청</span>
          <p class="hp-break hp-pre">{{ rollback.error }}</p>
        </div>
        <div
          v-else-if="
            rollback?.status === 'SUCCEEDED' && rollback.imageName === state.currentImageName
          "
          role="status"
          class="rollback__notice hp-fs--sm"
          data-testid="rollback-succeeded"
        >
          <x-status-badge color="success" size="small" text="되돌림" />
          <span>
            {{ rollback.finishedAt ? formatDateTime(rollback.finishedAt) : '' }}에 이전 버전으로
            되돌렸습니다.
          </span>
        </div>

        <p v-if="state.blockedReason && !inProgress" class="x-fc--secondary hp-fs--sm">
          {{ state.blockedReason }}
        </p>

        <p v-if="!state.versions.length" class="x-fc--secondary" data-testid="rollback-empty">
          되돌릴 이전 버전이 없습니다. 공개 승인을 두 번 이상 받으면 생깁니다.
        </p>
        <x-table
          v-else
          data-testid="rollback-versions"
          :columns="columns"
          :rows="state.versions"
          :row-key="versionKey"
          caption="되돌릴 수 있는 이전 버전"
        >
          <template #cell-approvedAt="{ row }">
            <span>{{ formatDate((row as RollbackVersion).approvedAt) }}</span>
          </template>
          <template #cell-changeLog="{ row }">
            <span class="rollback__change hp-break" :title="(row as RollbackVersion).changeLog">{{
              (row as RollbackVersion).changeLog
            }}</span>
            <span class="rollback__change x-fc--secondary hp-fs--sm">{{
              digestOf((row as RollbackVersion).imageName)
            }}</span>
            <span
              v-if="(row as RollbackVersion).unavailableReason"
              class="rollback__change x-fc--secondary hp-fs--sm"
              >{{ (row as RollbackVersion).unavailableReason }}</span
            >
          </template>
          <template #cell-backupCreatedAt="{ row }">
            <span v-if="(row as RollbackVersion).backupCreatedAt">{{
              formatDate((row as RollbackVersion).backupCreatedAt as string)
            }}</span>
            <span v-else class="x-fc--secondary">없음</span>
          </template>
          <template #cell-action="{ row }">
            <x-button
              size="small"
              icon="reverse-left"
              text="되돌리기"
              :disabled="!(row as RollbackVersion).available || !!state.blockedReason"
              :aria-label="`${formatDate((row as RollbackVersion).approvedAt)} 승인 버전으로 되돌리기`"
              @click="openConfirm(row as RollbackVersion)"
            />
          </template>
        </x-table>
      </template>
    </x-box>

    <x-modal v-model:open="confirmOpen" alert size="small" title="이 버전으로 되돌릴까요?">
      <template v-if="target">
        <p class="x-fc--secondary">
          공개 주소를 {{ formatDate(target.approvedAt) }}에 승인한 버전으로 되돌립니다. 데이터
          권한과 공개 범위는 지금 그대로입니다.
        </p>
        <div v-if="state?.appDatabase" class="rollback__warning" data-testid="rollback-data-loss">
          <p>
            공개 DB를
            <strong>{{
              target.backupCreatedAt ? formatDateTime(target.backupCreatedAt) : '그 버전'
            }}</strong>
            백업으로 되돌립니다. 그 뒤에 들어온 데이터는 사라집니다.
          </p>
          <p class="x-fc--secondary hp-fs--sm">
            지금 공개 DB는 지우기 전에 백업해 두므로 관리자에게 요청하면 옮길 수 있습니다. 데이터를
            지키려면 되돌리지 말고 고친 버전을 새로 공개해 주세요. 되돌리는 동안 공개 앱은 읽기만
            됩니다.
          </p>
          <x-checkbox
            v-model="dataLossConfirmed"
            text="그 뒤에 들어온 데이터가 사라지는 것을 확인했습니다"
          />
        </div>
      </template>
      <p v-if="submitError" role="alert" class="x-fc--error hp-fs--sm">{{ submitError }}</p>
      <template #action>
        <x-button text="취소" @click="confirmOpen = false" />
        <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 확인 함수 대신 창 안의 버튼을 씁니다. -->
        <x-button
          data-rollback-confirm
          shape="solid"
          color="warning"
          :disabled="submitting || (!!state?.appDatabase && !dataLossConfirmed)"
          :text="submitting ? '되돌리기를 시작하고 있습니다' : '되돌리기'"
          @click="submit"
        />
      </template>
    </x-modal>
  </x-page-contents>
</template>

<style scoped>
.rollback__notice {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-xs) var(--x-spacing-sm);
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.rollback__notice p {
  flex-basis: 100%;
}
.rollback__change {
  display: block;
}
.rollback__warning {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
</style>
