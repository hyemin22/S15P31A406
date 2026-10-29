<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import type { AppEnv, AppEnvRuntime, AppEnvVariable } from '@/api/appEnv'
import { SECRET_MASK, getAppEnv, updateAppEnv } from '@/api/appEnv'
import { ApiError } from '@/api/http'
import type { ProjectDetail } from '@/api/project'
import { formatDate, formatHourMinute } from '@/lib/format'
import DisabledReasonButton from '@/components/common/DisabledReasonButton.vue'
import AppEnvEditDialog from '@/components/project/AppEnvEditDialog.vue'
import type { XTableColumn } from '@/components/x'

const props = defineProps<{
  project: ProjectDetail
  /** 담당 현업자면 true. 관리자는 false로 넘겨 목록만 봅니다. 실제 권한은 API가 다시 확인합니다. */
  editable: boolean
}>()

/** 실행 중인 앱을 부르는 이름. 저장하면 이 주소의 앱이 다시 시작합니다. */
const RUNTIME_LABELS: Record<AppEnvRuntime, string> = {
  DEV: '확인용 주소',
  PROD: '공개 주소',
}

/** 화면만 있는 앱은 서버가 없어 환경 변수를 넣을 곳이 없습니다(서버는 ERR-ENV-01로 거절). */
const isStatic = computed(() => props.project.type === 'STATIC_WEBSITE')

const env = ref<AppEnv | null>(null)
const loading = ref(false)
const loadError = ref('')
/** 이 서버에 환경 변수 저장소가 설정되지 않음(ERR-ENV-04) */
const storeMissing = ref(false)
/** 저장 · 삭제 뒤에 보여 주는 안내 */
const savedNotice = ref('')

const editOpen = ref(false)
const editing = ref<AppEnvVariable | null>(null)
const deleteOpen = ref(false)
const deleting = ref<AppEnvVariable | null>(null)
const deleteSubmitting = ref(false)
const deleteError = ref('')

const variables = computed(() => env.value?.variables ?? [])
const atLimit = computed(() => !!env.value && variables.value.length >= env.value.maxVariables)
const columns = computed<XTableColumn[]>(() => [
  { key: 'key', label: '이름' },
  { key: 'value', label: '값' },
  { key: 'updatedAt', label: '바꾼 시각', width: '144px', nowrap: true },
  ...(props.editable
    ? [{ key: 'actions', label: '관리', width: '96px', align: 'right' as const }]
    : []),
])
/** 표 행. 표는 칸 이름으로 값을 꺼내므로 환경 변수를 그대로 넘깁니다. */
const rows = computed(() => variables.value as unknown as Record<string, unknown>[])
/** 표 셀 슬롯의 행을 환경 변수로 읽습니다. */
const asVariable = (row: unknown) => row as AppEnvVariable
const usageText = computed(() =>
  env.value
    ? `${variables.value.length} / ${env.value.maxVariables}개 · 값 하나는 ${env.value.maxValueBytes.toLocaleString()}바이트까지`
    : undefined,
)

/** 실행 중인 앱이 다시 시작한다는 안내. 실행 중인 앱이 없으면 다음 확인용 배포부터라고 알려 줍니다. */
function restartSentence(running: AppEnvRuntime[]): string {
  if (running.length === 0) return '지금 실행 중인 앱이 없어 다음 확인용 배포부터 적용됩니다.'
  const places = running.map((runtime) => RUNTIME_LABELS[runtime]).join(' · ')
  return `${places}의 앱이 1~2분 안에 새 값으로 다시 시작됩니다.`
}

const restartNotice = computed(() => {
  const running = env.value?.runningEnvs ?? []
  const sentence = restartSentence(running)
  return running.length ? `저장하면 ${sentence}` : sentence
})

function formatUpdatedAt(updatedAt: string | null): string {
  return updatedAt ? `${formatDate(updatedAt)} ${formatHourMinute(updatedAt)}` : '—'
}

async function load() {
  if (isStatic.value) return
  loading.value = true
  loadError.value = ''
  storeMissing.value = false
  try {
    env.value = await getAppEnv(props.project.projectId)
  } catch (error) {
    if (error instanceof ApiError && error.code === 'ERR-ENV-04') {
      storeMissing.value = true
    } else {
      loadError.value =
        error instanceof ApiError
          ? error.message
          : '환경 변수를 불러오지 못했습니다. 다시 시도해 주세요.'
    }
  } finally {
    loading.value = false
  }
}

function openAdd() {
  editing.value = null
  editOpen.value = true
}

function openEdit(variable: AppEnvVariable) {
  editing.value = variable
  editOpen.value = true
}

function openDelete(variable: AppEnvVariable) {
  deleting.value = variable
  deleteError.value = ''
  deleteOpen.value = true
}

function onSaved(saved: AppEnv) {
  env.value = saved
  savedNotice.value = `저장했습니다. ${restartSentence(saved.runningEnvs)}`
}

async function confirmDelete() {
  const target = deleting.value
  if (!target || deleteSubmitting.value) return
  deleteError.value = ''
  deleteSubmitting.value = true
  try {
    onSaved(await updateAppEnv(props.project.projectId, [{ key: target.key, delete: true }]))
    deleteOpen.value = false
  } catch (error) {
    deleteError.value =
      error instanceof ApiError ? error.message : '삭제하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    deleteSubmitting.value = false
  }
}

watch(
  () => props.project.projectId,
  () => {
    env.value = null
    savedNotice.value = ''
    void load()
  },
)

onMounted(load)
</script>

<template>
  <x-page-contents>
    <x-box title="환경 변수" contents-gap="medium">
      <!-- 화면만 있는 앱: API를 부르지 않고 안내만 보여 줍니다. -->
      <div v-if="isStatic" class="env-section__notes x-fc--secondary">
        <p>
          화면만 있는 앱은 환경 변수를 쓸 수 없습니다. 화면 코드는 모두 사용하는 사람의 브라우저로
          내려가서, 넣은 값도 그대로 드러나기 때문입니다.
        </p>
        <p>
          API 키처럼 숨겨야 하는 값이 필요하면 서버가 있는 템플릿(fullstack)으로 만들어 서버에서
          부르세요. 키를 코드나 <code>VITE_</code> 변수에 넣지 마세요.
        </p>
      </div>

      <p v-else-if="storeMissing" role="status" class="x-fc--secondary">
        이 서버에는 환경 변수 저장소가 설정되지 않았습니다. 관리자에게 문의해 주세요.
      </p>

      <p v-else-if="loadError" role="alert" class="x-fc--error">{{ loadError }}</p>

      <template v-else>
        <x-action-bar v-if="env" :description="usageText">
          <template v-if="editable">
            <DisabledReasonButton
              v-if="atLimit"
              :reason="`최대 ${env.maxVariables}개까지 등록할 수 있습니다`"
            >
              <x-icon icon="plus" />추가
            </DisabledReasonButton>
            <x-button v-else icon="plus" text="추가" @click="openAdd" />
          </template>
        </x-action-bar>

        <x-table
          :columns="columns"
          :rows="rows"
          row-key="key"
          :loading="!env"
          caption="환경 변수"
          empty-text="등록한 환경 변수가 없습니다."
        >
          <template #header-actions><span class="sr-only">관리</span></template>
          <template #cell-key="{ row }">
            <span class="hp-break">{{ asVariable(row).key }}</span>
          </template>
          <template #cell-value="{ row }">
            <span v-if="asVariable(row).secret" class="env-section__secret">
              <span aria-label="가린 값">{{ SECRET_MASK }}</span>
              <x-badge color="neutral" size="small">
                <x-icon icon="lock-01" size="xs" />비밀정보
              </x-badge>
            </span>
            <span v-else class="env-section__value hp-break" :title="asVariable(row).value ?? ''">
              {{ asVariable(row).value }}
            </span>
          </template>
          <template #cell-updatedAt="{ row }">
            <span class="x-fc--secondary">{{ formatUpdatedAt(asVariable(row).updatedAt) }}</span>
          </template>
          <template #cell-actions="{ row }">
            <span class="env-section__actions">
              <x-icon-button
                icon="edit-01"
                shape="borderless"
                size="small"
                :label="`${asVariable(row).key} 수정`"
                @click="openEdit(asVariable(row))"
              />
              <x-icon-button
                icon="trash-01"
                shape="borderless"
                size="small"
                :label="`${asVariable(row).key} 삭제`"
                @click="openDelete(asVariable(row))"
              />
            </span>
          </template>
        </x-table>

        <p v-if="savedNotice" role="status" class="env-section__notice hp-fs--sm">
          {{ savedNotice }}
        </p>

        <p v-if="!editable" class="x-fc--secondary hp-fs--sm">
          담당 현업자만 바꿀 수 있습니다. 비밀정보 값은 관리자에게도 보여 주지 않습니다.
        </p>

        <template v-else-if="env">
          <x-divider />
          <div class="env-section__guide hp-fs--sm">
            <p class="hp-fw--bold">적용 안내</p>
            <ul class="env-section__list x-fc--secondary">
              <li>값은 빌드할 때가 아니라 앱이 시작할 때 넣습니다. {{ restartNotice }}</li>
              <li>
                확인용과 공개 앱에 같은 값이 쓰입니다. 값만 바꿀 때는 공개 심사를 다시 받지 않아도
                됩니다.
              </li>
              <li>비밀정보는 저장한 뒤 다시 보여 주지 않습니다. 바꾸려면 새 값을 입력해 주세요.</li>
              <li>
                AI 도구(MCP)로는 일반 값만 등록할 수 있습니다. 비밀정보는 이 화면에서 입력해 주세요.
              </li>
            </ul>
            <details class="env-section__details">
              <summary class="hp-fw--bold">개발자용</summary>
              <p class="x-fc--secondary">
                서버 코드에서 <code>System.getenv("KEY")</code> 또는 Spring 설정의
                <code>${KEY}</code>로 읽습니다. 값은 앱의 Kubernetes Secret에 저장해 컨테이너 환경
                변수로 넣습니다.
              </p>
            </details>
          </div>
        </template>
      </template>
    </x-box>

    <AppEnvEditDialog
      v-if="editable && env"
      v-model:open="editOpen"
      :project-id="project.projectId"
      :variable="editing"
      :existing-keys="variables.map((variable) => variable.key)"
      :max-value-bytes="env.maxValueBytes"
      @saved="onSaved"
    />

    <x-modal
      v-if="editable"
      v-model:open="deleteOpen"
      alert
      size="small"
      :title="`${deleting?.key}을(를) 삭제할까요?`"
    >
      <p class="x-fc--secondary">
        실행 중인 앱은 이 값 없이 다시 시작됩니다.
        <template v-if="deleting?.secret"> 비밀정보는 지우면 되살릴 수 없습니다. </template>
      </p>
      <p v-if="deleteError" role="alert" class="x-fc--error hp-fs--sm">{{ deleteError }}</p>
      <template #action>
        <x-button text="취소" @click="deleteOpen = false" />
        <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 확인 함수 대신 창 안의 버튼을 씁니다. -->
        <x-button
          data-env-delete-confirm
          shape="solid"
          color="error"
          :disabled="deleteSubmitting"
          :text="deleteSubmitting ? '삭제하고 있습니다' : '삭제'"
          @click="confirmDelete"
        />
      </template>
    </x-modal>
  </x-page-contents>
</template>

<style scoped>
.env-section__notes,
.env-section__guide {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.env-section__secret {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--x-spacing-sm);
}
.env-section__value {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
}
.env-section__actions {
  display: inline-flex;
  gap: var(--x-spacing-2xs);
}
.env-section__notice {
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.env-section__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding-left: var(--x-spacing-lg-xl);
  list-style: disc;
}
.env-section__details {
  padding: var(--x-spacing-md);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.env-section__details summary {
  cursor: pointer;
}
.env-section__details p {
  margin-top: var(--x-spacing-sm);
}
</style>
