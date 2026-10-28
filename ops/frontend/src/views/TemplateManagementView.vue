<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { CheckCircle2Icon, ExternalLinkIcon, InfoIcon, PencilIcon, XIcon } from '@lucide/vue'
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
import { cn } from '@/lib/utils'
import { Button } from '@/components/ui/button'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import { Textarea } from '@/components/ui/textarea'
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog'
import {
  Table,
  TableBody,
  TableCell,
  TableEmpty,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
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

function validate(): boolean {
  repoUrlError.value = repoUrl.value.trim() === '' ? '저장소 주소를 입력해 주세요.' : null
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
      repoUrlError.value = field.reason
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
      <p class="text-caption text-muted-foreground">
        현업자가 새 프로젝트를 만들 때 고르는 표준 템플릿의 설명 · 저장소 · 지원 상태를 관리합니다.
      </p>
    </template>
  </PageHeader>

  <p class="flex items-start gap-3 rounded-lg bg-info-soft px-4 py-3 text-info-soft-foreground">
    <InfoIcon class="mt-0.5 size-4 shrink-0" aria-hidden="true" />
    <span>
      템플릿 추가 · 삭제와 이름 변경은 이 화면에서 할 수 없습니다. 앱 타입이 템플릿 이름으로 정해져
      배포 플랫폼 코드도 함께 바꿔야 하므로 개발팀에 요청해 주세요.
    </span>
  </p>

  <p
    v-if="notice"
    class="flex items-start gap-3 rounded-lg bg-success-soft px-4 py-3 text-success-soft-foreground"
    role="status"
  >
    <CheckCircle2Icon class="mt-0.5 size-4 shrink-0" aria-hidden="true" />
    <span class="flex-1">{{ notice }}</span>
    <Button variant="ghost" size="icon-xs" aria-label="완료 알림 닫기" @click="notice = null">
      <XIcon aria-hidden="true" />
    </Button>
  </p>
  <p v-if="loadError" role="alert" class="text-danger">{{ loadError }}</p>

  <SectionCard v-else body-class="p-0">
    <Table :aria-busy="loading">
      <TableHeader>
        <TableRow>
          <TableHead>템플릿</TableHead>
          <TableHead>앱 타입</TableHead>
          <TableHead>저장소</TableHead>
          <TableHead>상태</TableHead>
          <TableHead class="text-right">사용 앱</TableHead>
          <TableHead>최근 변경</TableHead>
          <TableHead><span class="sr-only">작업</span></TableHead>
        </TableRow>
      </TableHeader>
      <TableBody :class="cn(loading && templates.length > 0 && 'opacity-50')">
        <TableRow v-for="template in templates" :key="template.templateId">
          <TableCell class="max-w-[320px]">
            <b class="font-bold">{{ template.name }}</b>
            <div
              v-if="template.description"
              class="truncate text-caption text-muted-foreground"
              :title="template.description"
            >
              {{ template.description }}
            </div>
          </TableCell>
          <TableCell>{{ appTypeLabel(template.appType) }}</TableCell>
          <TableCell class="text-caption">
            <a
              v-if="repoHref(template.repoUrl)"
              :href="repoHref(template.repoUrl)!"
              target="_blank"
              rel="noopener noreferrer"
              class="inline-flex items-center gap-1 text-primary hover:underline"
            >
              {{ template.repoUrl }}
              <ExternalLinkIcon class="size-3.5 shrink-0" aria-hidden="true" />
              <span class="sr-only">(새 탭에서 열림)</span>
            </a>
            <template v-else>{{ template.repoUrl }}</template>
          </TableCell>
          <TableCell>
            <StatusBadge :tone="template.status === 'ACTIVE' ? 'success' : 'neutral'">
              {{ TEMPLATE_STATUS_LABELS[template.status] }}
            </StatusBadge>
          </TableCell>
          <TableCell class="text-right">{{ formatNumber(template.appCount) }}개</TableCell>
          <TableCell class="text-muted-foreground">{{ formatDate(template.updatedAt) }}</TableCell>
          <TableCell class="text-right whitespace-nowrap">
            <Button
              variant="ghost"
              size="icon-sm"
              :aria-label="`${template.name} 수정`"
              @click="openForm(template)"
            >
              <PencilIcon aria-hidden="true" />
            </Button>
          </TableCell>
        </TableRow>
        <SkeletonTableRows
          v-if="loading && templates.length === 0"
          :columns="7"
          label="템플릿을 불러오는 중"
        />
        <TableEmpty v-else-if="!loading && templates.length === 0" :colspan="7">
          등록된 템플릿이 없습니다.
        </TableEmpty>
      </TableBody>
    </Table>
  </SectionCard>

  <Dialog :open="editing !== null" @update:open="onFormOpen">
    <DialogContent class="sm:max-w-lg">
      <DialogHeader>
        <DialogTitle class="text-lg font-bold">템플릿 수정</DialogTitle>
        <DialogDescription>
          프로젝트를 등록하면 이 저장소를 Fork합니다. 바꾼 값은 다음에 만드는 프로젝트부터
          적용됩니다.
        </DialogDescription>
      </DialogHeader>

      <form
        id="template-form"
        class="flex flex-col gap-5"
        novalidate
        @submit.prevent="requestSubmit"
      >
        <div class="flex flex-col gap-1">
          <span class="font-bold">이름</span>
          <span>{{ editing?.name }}</span>
          <p class="text-caption text-muted-foreground">
            앱 타입({{ appTypeLabel(editing?.appType ?? null) }})이 이름으로 정해져 바꿀 수
            없습니다.
          </p>
        </div>

        <div class="flex flex-col gap-2">
          <label for="template-repo-url" class="font-bold">저장소 주소</label>
          <Input
            id="template-repo-url"
            v-model="repoUrl"
            :maxlength="REPO_URL_MAX_LENGTH"
            placeholder="예: https://lab.ssafy.com/gscode/template-dashboard"
            :aria-invalid="repoUrlError !== null || undefined"
            aria-describedby="template-repo-url-hint"
          />
          <p v-if="repoUrlError" role="alert" class="text-caption text-danger">
            {{ repoUrlError }}
          </p>
          <p id="template-repo-url-hint" class="text-caption text-muted-foreground">
            플랫폼 GitLab의 https 프로젝트 주소입니다. 바꾸면 플랫폼 계정으로 읽을 수 있는지
            확인합니다.
          </p>
        </div>

        <fieldset class="flex flex-col gap-2">
          <legend class="mb-2 font-bold">상태</legend>
          <RadioGroup
            :model-value="status"
            class="flex flex-wrap gap-2"
            aria-label="상태"
            @update:model-value="selectStatus"
          >
            <label
              v-for="value in STATUSES"
              :key="value"
              :for="`template-status-${value}`"
              :class="
                cn(
                  'flex cursor-pointer items-center gap-2 rounded-lg px-3 py-2 ring-1 ring-border ring-inset',
                  status === value && 'bg-primary/5 ring-2 ring-primary',
                )
              "
            >
              <RadioGroupItem :id="`template-status-${value}`" :value="value" />
              {{ TEMPLATE_STATUS_LABELS[value] }}
            </label>
          </RadioGroup>
          <p class="text-caption text-muted-foreground">
            지원 종료한 템플릿은 새 프로젝트 등록 목록에서 빠집니다.
          </p>
        </fieldset>

        <div class="flex flex-col gap-2">
          <label for="template-description" class="font-bold">
            설명 <span class="text-caption font-normal text-muted-foreground">선택</span>
          </label>
          <Textarea
            id="template-description"
            v-model="description"
            :maxlength="DESCRIPTION_MAX_LENGTH"
            class="min-h-20"
          />
        </div>

        <p v-if="formError" role="alert" class="text-danger">{{ formError }}</p>
      </form>

      <DialogFooter>
        <Button variant="secondary" :disabled="submitting" @click="closeForm">취소</Button>
        <Button type="submit" form="template-form" :disabled="submitting">
          {{ submitting ? '저장 중…' : '저장' }}
        </Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>

  <AlertDialog :open="confirmingDeprecate" @update:open="onConfirmOpen">
    <AlertDialogContent class="sm:max-w-[500px]">
      <AlertDialogHeader>
        <AlertDialogTitle class="text-lg font-bold">
          {{ editing?.name }} 템플릿의 지원을 끝낼까요?
        </AlertDialogTitle>
        <AlertDialogDescription>
          새 프로젝트 등록 목록에서 빠집니다. 이미 만든 앱에는 영향 없습니다.
        </AlertDialogDescription>
      </AlertDialogHeader>
      <AlertDialogFooter>
        <AlertDialogCancel variant="secondary" :disabled="submitting">취소</AlertDialogCancel>
        <!-- 실패하면 확인 창을 닫고 수정 창에 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
        <Button variant="destructive" :disabled="submitting" @click="submit">
          {{ submitting ? '저장 중…' : '지원 종료' }}
        </Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
</template>
