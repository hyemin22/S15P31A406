<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, errorMessage } from '@/api/client'
import {
  TEMPLATE_APP_TYPE_LABELS,
  TEMPLATE_STATUS_LABELS,
  getAdminTemplates,
  updateTemplate,
  type AdminTemplate,
  type TemplateAppType,
  type TemplateStatus,
} from '@/api/template'
import { formatDate, formatNumber } from '@/lib/format'
import type { XTableColumn } from '@/components/x'
import PageHeader from '@/components/common/PageHeader.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'

// 표준 템플릿 관리(TMPL-04 · 05, S15P31A406-358). 설명 · 저장소 주소 · 상태만 고치고,
// 이름은 앱 타입 대응(서버 TemplateAppTypes)의 기준이라 바꾸지 않습니다. 추가 · 삭제는 코드도 바꿔야 해서 두지 않습니다.

// 서버(UpdateTemplateRequest)와 같은 길이 제한
const REPO_URL_MAX_LENGTH = 500
const DESCRIPTION_MAX_LENGTH = 2000

const STATUSES = Object.keys(TEMPLATE_STATUS_LABELS) as TemplateStatus[]

const templates = ref<AdminTemplate[]>([])
const loading = ref(true)
const loadError = ref<string | null>(null)
const notice = ref<string | null>(null)

async function load() {
  loading.value = true
  try {
    templates.value = await getAdminTemplates()
    loadError.value = null
  } catch (error) {
    loadError.value = errorMessage(error)
  } finally {
    loading.value = false
  }
}

onMounted(load)

function appTypeLabel(appType: string | null): string {
  if (appType === null) return '대응 없음'
  return TEMPLATE_APP_TYPE_LABELS[appType as TemplateAppType] ?? appType
}

// 저장소 주소가 https 주소일 때만 새 탭 링크로 엽니다. 예전 값(group/project 경로)은 글자로 보여 줍니다.
function repoHref(repoUrl: string): string | null {
  return repoUrl.startsWith('https://') ? repoUrl : null
}

const COLUMNS: XTableColumn[] = [
  { key: 'name', label: '템플릿', width: '320px' },
  { key: 'appType', label: '앱 타입', nowrap: true },
  { key: 'repoUrl', label: '저장소' },
  { key: 'status', label: '상태', nowrap: true },
  { key: 'appCount', label: '사용 앱', align: 'right', nowrap: true },
  { key: 'updatedAt', label: '최근 변경', nowrap: true },
  { key: 'actions', label: '작업', align: 'right', nowrap: true },
]

// 수정 대화상자. 열 때마다 고칠 템플릿의 값으로 다시 채웁니다.
const editing = ref<AdminTemplate | null>(null)
const repoUrl = ref('')
const status = ref<TemplateStatus>('ACTIVE')
const description = ref('')
const submitting = ref(false)
const repoUrlError = ref<string | null>(null)
const formError = ref<string | null>(null)
// 지원을 끝내기 전에 묻는 확인 창
const confirmingDeprecate = ref(false)

function openForm(template: AdminTemplate) {
  editing.value = template
  repoUrl.value = template.repoUrl
  status.value = template.status
  description.value = template.description ?? ''
  repoUrlError.value = null
  formError.value = null
  notice.value = null
  confirmingDeprecate.value = false
}

function closeForm() {
  editing.value = null
}

function onFormOpen(open: boolean) {
  if (!open && !submitting.value) closeForm()
}

function selectStatus(value: unknown) {
  const next = STATUSES.find((item) => item === value)
  if (next) status.value = next
}

const statusItems = STATUSES.map((value) => ({ value, text: TEMPLATE_STATUS_LABELS[value] }))

// 저장소 주소 오류는 x-form 검사로 입력칸 아래에 보여 줍니다(aria-invalid). 다음 제출 때 다시 정합니다.
const formRef = ref<{ validate: () => boolean } | null>(null)
const repoUrlRule = () => repoUrlError.value ?? true

function showRepoUrlError(message: string | null) {
  repoUrlError.value = message
  formRef.value?.validate()
}

function validate(): boolean {
  showRepoUrlError(repoUrl.value.trim() === '' ? '저장소 주소를 입력해 주세요.' : null)
  return repoUrlError.value === null
}

function requestSubmit() {
  if (submitting.value) return
  formError.value = null
  if (!validate()) return
  if (editing.value?.status === 'ACTIVE' && status.value === 'DEPRECATED') {
    confirmingDeprecate.value = true
    return
  }
  void submit()
}

function onConfirmOpen(open: boolean) {
  if (!open && !submitting.value) confirmingDeprecate.value = false
}

async function submit() {
  const template = editing.value
  if (!template || submitting.value) return
  submitting.value = true
  try {
    const saved = await updateTemplate(template.templateId, {
      description: description.value.trim() || null,
      repoUrl: repoUrl.value.trim(),
      status: status.value,
    })
    notice.value = `${saved.name} 템플릿을 수정했습니다.`
    confirmingDeprecate.value = false
    closeForm()
    await load()
  } catch (error) {
    confirmingDeprecate.value = false
    // 저장소 주소가 틀리거나 읽을 수 없으면(400) 입력란 아래에, 마지막 지원 중 템플릿(ERR-TMPL-02, 409)은
    // 대화상자에 서버 이유를 보여 주고 창을 닫지 않습니다.
    const field =
      error instanceof ApiError ? error.fields.find((item) => item.field === 'repoUrl') : undefined
    if (field) {
      showRepoUrlError(field.reason)
      return
    }
    formError.value =
      error instanceof ApiError && error.status === 400 && error.fields.length > 0
        ? error.fields[0]!.reason
        : errorMessage(error, '템플릿을 찾을 수 없습니다. 목록을 새로고침해 주세요.')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <PageHeader title="템플릿 관리">
    <template #description>
      <p>
        현업자가 새 프로젝트를 만들 때 고르는 표준 템플릿의 설명 · 저장소 · 지원 상태를 관리합니다.
      </p>
    </template>
  </PageHeader>

  <p class="tmpl-notice tmpl-notice--info">
    <x-icon icon="info-circle" size="sm" class="tmpl-notice__icon" />
    <span>
      템플릿 추가 · 삭제와 이름 변경은 이 화면에서 할 수 없습니다. 앱 타입이 템플릿 이름으로 정해져
      배포 플랫폼 코드도 함께 바꿔야 하므로 개발팀에 요청해 주세요.
    </span>
  </p>

  <p v-if="notice" class="tmpl-notice tmpl-notice--success" role="status">
    <x-icon icon="check-circle" size="sm" class="tmpl-notice__icon" />
    <span class="hp-grow">{{ notice }}</span>
    <x-icon-button
      icon="x-close"
      shape="borderless"
      size="xsmall"
      label="완료 알림 닫기"
      @click="notice = null"
    />
  </p>
  <p v-if="loadError" role="alert" class="x-fc--error">{{ loadError }}</p>

  <SectionCard v-else>
    <span v-if="loading && templates.length === 0" role="status" class="sr-only"
      >템플릿을 불러오는 중</span
    >
    <x-table
      :columns="COLUMNS"
      :rows="templates"
      row-key="templateId"
      :loading="loading && templates.length === 0"
      :aria-busy="loading"
      :class="{ 'tmpl-table--stale': loading && templates.length > 0 }"
      caption="템플릿 목록"
      empty-text="등록된 템플릿이 없습니다."
    >
      <template #cell-name="{ row }">
        <b class="hp-fw--bold">{{ row.name }}</b>
        <div
          v-if="row.description"
          class="tmpl-table__description hp-truncate x-fc--secondary"
          :title="row.description"
        >
          {{ row.description }}
        </div>
      </template>
      <template #cell-appType="{ row }">{{ appTypeLabel(row.appType) }}</template>
      <template #cell-repoUrl="{ row }">
        <a
          v-if="repoHref(row.repoUrl)"
          :href="repoHref(row.repoUrl)!"
          target="_blank"
          rel="noopener noreferrer"
          class="tmpl-table__repo x-fc--primary"
        >
          {{ row.repoUrl }}
          <x-icon icon="link-external-01" size="xs" />
          <span class="sr-only">(새 탭에서 열림)</span>
        </a>
        <template v-else>{{ row.repoUrl }}</template>
      </template>
      <template #cell-status="{ row }">
        <StatusBadge :tone="row.status === 'ACTIVE' ? 'success' : 'neutral'">
          {{ TEMPLATE_STATUS_LABELS[row.status as TemplateStatus] }}
        </StatusBadge>
      </template>
      <template #cell-appCount="{ row }">{{ formatNumber(row.appCount) }}개</template>
      <template #cell-updatedAt="{ row }">
        <span class="x-fc--secondary">{{ formatDate(row.updatedAt) }}</span>
      </template>
      <template #header-actions><span class="sr-only">작업</span></template>
      <template #cell-actions="{ row }">
        <x-icon-button
          icon="edit-01"
          shape="borderless"
          size="small"
          :label="`${row.name} 수정`"
          @click="openForm(row)"
        />
      </template>
    </x-table>
  </SectionCard>

  <x-modal :open="editing !== null" title="템플릿 수정" size="medium" @update:open="onFormOpen">
    <x-box contents-gap="medium">
      <p class="x-fc--secondary">
        프로젝트를 등록하면 이 저장소를 Fork합니다. 바꾼 값은 다음에 만드는 프로젝트부터 적용됩니다.
      </p>

      <x-form id="template-form" ref="formRef" @submit="requestSubmit">
        <x-form-item label="이름">
          <x-box contents-gap="xsmall">
            <span>{{ editing?.name }}</span>
            <p class="x-fc--tertiary">
              앱 타입({{ appTypeLabel(editing?.appType ?? null) }})이 이름으로 정해져 바꿀 수
              없습니다.
            </p>
          </x-box>
        </x-form-item>

        <x-form-item label="저장소 주소">
          <x-box contents-gap="xsmall">
            <x-text-field
              v-model="repoUrl"
              name="repoUrl"
              :maxlength="REPO_URL_MAX_LENGTH"
              placeholder="예: https://lab.ssafy.com/gscode/template-dashboard"
              :rules="repoUrlRule"
              helper-text="플랫폼 GitLab의 https 프로젝트 주소입니다. 바꾸면 플랫폼 계정으로 읽을 수 있는지 확인합니다."
            />
            <!-- 오류 문구는 입력칸 아래에 보이고, 화면 읽기 프로그램에는 바로 알립니다. -->
            <p v-if="repoUrlError" role="alert" class="sr-only">{{ repoUrlError }}</p>
          </x-box>
        </x-form-item>

        <x-form-item label="상태">
          <x-box contents-gap="xsmall">
            <x-radio-field
              :model-value="status"
              :items="statusItems"
              aria-label="상태"
              @update:model-value="selectStatus"
            />
            <p class="x-fc--tertiary">지원 종료한 템플릿은 새 프로젝트 등록 목록에서 빠집니다.</p>
          </x-box>
        </x-form-item>

        <x-form-item>
          <template #label>설명 <span class="tmpl-form__optional">선택</span></template>
          <x-text-area
            v-model="description"
            name="description"
            :rows="3"
            :maxlength="DESCRIPTION_MAX_LENGTH"
          />
        </x-form-item>

        <p v-if="formError" role="alert" class="tmpl-form__error x-fc--error">{{ formError }}</p>
      </x-form>
    </x-box>
    <template #action>
      <x-button text="취소" :disabled="submitting" @click="closeForm" />
      <x-button
        type="submit"
        form="template-form"
        shape="solid"
        color="primary"
        :text="submitting ? '저장 중…' : '저장'"
        :disabled="submitting"
      />
    </template>
  </x-modal>

  <x-modal
    :open="confirmingDeprecate"
    alert
    :closable="false"
    :title="`${editing?.name} 템플릿의 지원을 끝낼까요?`"
    size="medium"
    @update:open="onConfirmOpen"
  >
    <p class="x-fc--secondary">
      새 프로젝트 등록 목록에서 빠집니다. 이미 만든 앱에는 영향 없습니다.
    </p>
    <template #action>
      <x-button text="취소" :disabled="submitting" @click="onConfirmOpen(false)" />
      <!-- 실패하면 확인 창을 닫고 수정 창에 이유를 보여 줍니다. -->
      <x-button
        shape="solid"
        color="error"
        :text="submitting ? '저장 중…' : '지원 종료'"
        :disabled="submitting"
        @click="submit"
      />
    </template>
  </x-modal>
</template>

<style scoped>
.tmpl-notice {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-md);
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border-radius: var(--x-radius-lg);
}
.tmpl-notice__icon {
  margin-top: var(--x-spacing-2xs);
}
.tmpl-notice--info {
  background: var(--x-color-badge-info-bg);
  color: var(--x-color-badge-info-fg);
}
.tmpl-notice--success {
  background: var(--x-color-badge-success-bg);
  color: var(--x-color-badge-success-fg);
}
.tmpl-table--stale {
  opacity: var(--x-opacity-disabled);
}
.tmpl-table__description {
  max-width: 320px;
}
.tmpl-table__repo {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.tmpl-table__repo:hover {
  text-decoration: underline;
}
.tmpl-form__optional {
  margin-left: var(--x-spacing-xs);
  color: var(--x-color-fg-tertiary);
  font-size: 12px;
  font-weight: 400;
}
.tmpl-form__error {
  grid-column: 1 / -1;
  padding-top: var(--x-spacing-sm);
}
</style>
