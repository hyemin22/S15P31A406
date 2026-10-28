<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { LockIcon, PencilIcon, PlusIcon, Trash2Icon } from '@lucide/vue'
import type { AppEnv, AppEnvRuntime, AppEnvVariable } from '@/api/appEnv'
import { SECRET_MASK, getAppEnv, updateAppEnv } from '@/api/appEnv'
import { ApiError } from '@/api/http'
import type { ProjectDetail } from '@/api/project'
import { formatDate, formatHourMinute } from '@/lib/format'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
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
import DisabledReasonButton from '@/components/common/DisabledReasonButton.vue'
import SectionCard from '@/components/common/SectionCard.vue'
import SkeletonTableRows from '@/components/common/skeleton/SkeletonTableRows.vue'
import AppEnvEditDialog from '@/components/project/AppEnvEditDialog.vue'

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
const columns = computed(() => (props.editable ? 4 : 3))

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
  <SectionCard title="환경 변수">
    <template v-if="!isStatic && env && editable" #actions>
      <DisabledReasonButton
        v-if="atLimit"
        size="sm"
        :reason="`최대 ${env.maxVariables}개까지 등록할 수 있습니다`"
      >
        <PlusIcon aria-hidden="true" />추가
      </DisabledReasonButton>
      <Button v-else size="sm" variant="outline" @click="openAdd">
        <PlusIcon aria-hidden="true" />추가
      </Button>
    </template>

    <!-- 화면만 있는 앱: API를 부르지 않고 안내만 보여 줍니다. -->
    <div v-if="isStatic" class="flex flex-col gap-2 text-muted-foreground">
      <p>
        화면만 있는 앱은 환경 변수를 쓸 수 없습니다. 화면 코드는 모두 사용하는 사람의 브라우저로
        내려가서, 넣은 값도 그대로 드러나기 때문입니다.
      </p>
      <p>
        API 키처럼 숨겨야 하는 값이 필요하면 서버가 있는 템플릿(fullstack)으로 만들어 서버에서
        부르세요. 키를 코드나 <code class="font-mono">VITE_</code> 변수에 넣지 마세요.
      </p>
    </div>

    <p v-else-if="storeMissing" role="status" class="text-muted-foreground">
      이 서버에는 환경 변수 저장소가 설정되지 않았습니다. 관리자에게 문의해 주세요.
    </p>

    <p v-else-if="loadError" role="alert" class="text-danger">{{ loadError }}</p>

    <template v-else>
      <Table :aria-busy="loading">
        <TableHeader>
          <TableRow>
            <TableHead>이름</TableHead>
            <TableHead>값</TableHead>
            <TableHead class="w-36">바꾼 시각</TableHead>
            <TableHead v-if="editable" class="w-24"><span class="sr-only">관리</span></TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          <SkeletonTableRows
            v-if="!env"
            :columns="columns"
            :rows="2"
            label="환경 변수를 불러오는 중"
          />
          <TableEmpty v-else-if="variables.length === 0" :colspan="columns">
            등록한 환경 변수가 없습니다.
          </TableEmpty>
          <TableRow v-for="variable in variables" :key="variable.key" data-env-row>
            <TableCell class="font-mono break-all whitespace-normal">{{ variable.key }}</TableCell>
            <TableCell class="whitespace-normal">
              <span v-if="variable.secret" class="flex flex-wrap items-center gap-2">
                <span class="font-mono" aria-label="가린 값">{{ SECRET_MASK }}</span>
                <Badge variant="secondary"><LockIcon aria-hidden="true" />비밀정보</Badge>
              </span>
              <span v-else class="line-clamp-2 font-mono break-all" :title="variable.value ?? ''">
                {{ variable.value }}
              </span>
            </TableCell>
            <TableCell class="text-muted-foreground">
              {{ formatUpdatedAt(variable.updatedAt) }}
            </TableCell>
            <TableCell v-if="editable" class="text-right">
              <Button
                size="icon-sm"
                variant="ghost"
                :aria-label="`${variable.key} 수정`"
                @click="openEdit(variable)"
              >
                <PencilIcon aria-hidden="true" />
              </Button>
              <Button
                size="icon-sm"
                variant="ghost"
                :aria-label="`${variable.key} 삭제`"
                @click="openDelete(variable)"
              >
                <Trash2Icon aria-hidden="true" />
              </Button>
            </TableCell>
          </TableRow>
        </TableBody>
      </Table>

      <p v-if="env" class="text-caption text-muted-foreground">
        {{ variables.length }} / {{ env.maxVariables }}개 · 값 하나는
        {{ env.maxValueBytes.toLocaleString() }}바이트까지
      </p>

      <p v-if="savedNotice" role="status" class="rounded-lg bg-muted p-3 text-caption">
        {{ savedNotice }}
      </p>

      <p v-if="!editable" class="text-caption text-muted-foreground">
        담당 현업자만 바꿀 수 있습니다. 비밀정보 값은 관리자에게도 보여 주지 않습니다.
      </p>

      <div v-else-if="env" class="flex flex-col gap-2 border-t pt-4 text-caption">
        <p class="font-bold">적용 안내</p>
        <ul class="flex list-disc flex-col gap-1 pl-5 text-muted-foreground">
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
        <details class="rounded-lg border p-3">
          <summary class="cursor-pointer font-bold">개발자용</summary>
          <p class="mt-2 text-muted-foreground">
            서버 코드에서 <code class="font-mono">System.getenv("KEY")</code> 또는 Spring 설정의
            <code class="font-mono">${KEY}</code>로 읽습니다. 값은 앱의 Kubernetes Secret에 저장해
            컨테이너 환경 변수로 넣습니다.
          </p>
        </details>
      </div>
    </template>

    <AppEnvEditDialog
      v-if="editable && env"
      v-model:open="editOpen"
      :project-id="project.projectId"
      :variable="editing"
      :existing-keys="variables.map((variable) => variable.key)"
      :max-value-bytes="env.maxValueBytes"
      @saved="onSaved"
    />

    <AlertDialog v-if="editable" v-model:open="deleteOpen">
      <AlertDialogContent class="text-body">
        <AlertDialogHeader>
          <AlertDialogTitle class="text-card-title font-bold">
            {{ deleting?.key }}을(를) 삭제할까요?
          </AlertDialogTitle>
          <AlertDialogDescription class="text-caption">
            실행 중인 앱은 이 값 없이 다시 시작됩니다.
            <template v-if="deleting?.secret"> 비밀정보는 지우면 되살릴 수 없습니다. </template>
          </AlertDialogDescription>
        </AlertDialogHeader>
        <p v-if="deleteError" role="alert" class="text-caption text-danger">{{ deleteError }}</p>
        <AlertDialogFooter>
          <AlertDialogCancel>취소</AlertDialogCancel>
          <!-- 실패하면 창을 닫지 않고 이유를 보여 주려고 AlertDialogAction 대신 일반 버튼을 씁니다. -->
          <Button
            data-env-delete-confirm
            variant="destructive"
            :disabled="deleteSubmitting"
            @click="confirmDelete"
          >
            {{ deleteSubmitting ? '삭제하고 있습니다' : '삭제' }}
          </Button>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  </SectionCard>
</template>
