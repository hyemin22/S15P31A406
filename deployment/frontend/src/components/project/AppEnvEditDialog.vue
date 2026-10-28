<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { AppEnv, AppEnvVariable } from '@/api/appEnv'
import { updateAppEnv } from '@/api/appEnv'
import { ApiError } from '@/api/http'
import { envKeyProblem, utf8ByteLength } from '@/lib/appEnvRules'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'

const props = defineProps<{
  projectId: number
  /** 고칠 항목. null이면 새로 추가합니다. */
  variable: AppEnvVariable | null
  /** 이미 있는 이름. 추가할 때 덮어쓰지 않도록 미리 막습니다. */
  existingKeys: string[]
  maxValueBytes: number
}>()

const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{
  saved: [env: AppEnv]
}>()

const key = ref('')
const value = ref('')
const secret = ref(false)
const keyError = ref('')
const valueError = ref('')
const errorMessage = ref('')
const errorReasons = ref<string[]>([])
const submitting = ref(false)

const editing = computed(() => props.variable !== null)
/** 저장된 비밀정보는 값을 돌려받지 못하므로 고칠 때 새 값을 받아야 합니다. */
const editingSecret = computed(() => props.variable?.secret === true)

// 열 때마다 고칠 항목의 지금 값으로 다시 채웁니다. 비밀정보 값은 비워 둡니다.
watch(open, (isOpen) => {
  if (!isOpen) return
  key.value = props.variable?.key ?? ''
  value.value = props.variable?.secret ? '' : (props.variable?.value ?? '')
  secret.value = props.variable?.secret ?? false
  keyError.value = ''
  valueError.value = ''
  errorMessage.value = ''
  errorReasons.value = []
})

function validate(): boolean {
  keyError.value = ''
  valueError.value = ''
  if (!editing.value) {
    keyError.value = key.value === '' ? '이름을 입력해 주세요.' : (envKeyProblem(key.value) ?? '')
    if (!keyError.value && props.existingKeys.includes(key.value)) {
      keyError.value = '이미 있는 이름입니다. 목록에서 수정해 주세요.'
    }
  }
  if (value.value === '') {
    valueError.value = editingSecret.value
      ? '저장된 비밀정보는 다시 보여 주지 않습니다. 새 값을 입력해 주세요.'
      : '값을 입력해 주세요.'
  } else if (utf8ByteLength(value.value) > props.maxValueBytes) {
    valueError.value = `값이 너무 깁니다. ${props.maxValueBytes.toLocaleString()}바이트까지 쓸 수 있습니다.`
  }
  return !keyError.value && !valueError.value
}

/** 서버의 필드 오류(variables[0].key 같은 위치)를 이름 · 값 칸에 나눠 붙이고, 나머지는 아래에 모읍니다. */
function showApiError(error: ApiError) {
  errorMessage.value = error.message
  const others: string[] = []
  for (const field of error.fields) {
    if (field.field.endsWith('.key')) keyError.value = field.reason
    else if (field.field.endsWith('.value')) valueError.value = field.reason
    else others.push(field.reason)
  }
  errorReasons.value = others
}

async function submit() {
  if (submitting.value) return
  errorMessage.value = ''
  errorReasons.value = []
  if (!validate()) return
  submitting.value = true
  try {
    const env = await updateAppEnv(props.projectId, [
      { key: key.value, value: value.value, secret: secret.value },
    ])
    emit('saved', env)
    open.value = false
  } catch (error) {
    if (error instanceof ApiError) showApiError(error)
    else errorMessage.value = '저장하지 못했습니다. 다시 시도해 주세요.'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="text-body sm:max-w-lg">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">
          {{ editing ? '환경 변수 수정' : '환경 변수 추가' }}
        </DialogTitle>
        <DialogDescription class="text-caption">
          저장하면 실행 중인 앱이 새 값으로 다시 시작됩니다.
        </DialogDescription>
      </DialogHeader>

      <form id="app-env-form" class="flex flex-col gap-5" @submit.prevent="submit">
        <div class="flex flex-col gap-2">
          <template v-if="editing">
            <span class="font-bold">이름</span>
            <p id="env-key" class="font-mono break-all">{{ key }}</p>
            <p class="text-caption text-muted-foreground">
              이름은 바꿀 수 없습니다. 바꾸려면 지우고 새로 추가해 주세요.
            </p>
          </template>
          <template v-else>
            <label for="env-key" class="font-bold">이름</label>
            <Input
              id="env-key"
              v-model.trim="key"
              autocomplete="off"
              spellcheck="false"
              maxlength="64"
              placeholder="예: OPENAI_API_KEY"
              :aria-invalid="keyError ? true : undefined"
              aria-describedby="env-key-help"
              class="h-10 font-mono"
            />
            <p id="env-key-help" class="text-caption text-muted-foreground">
              영어 대문자 · 숫자 · 밑줄(_)만 씁니다.
            </p>
          </template>
          <p v-if="keyError" class="text-caption text-danger">{{ keyError }}</p>
        </div>

        <label class="flex items-start gap-2">
          <Checkbox
            id="env-secret"
            class="mt-1"
            :model-value="secret"
            @update:model-value="secret = $event === true"
          />
          <span class="flex flex-col">
            <span class="font-bold">비밀정보</span>
            <span class="text-caption text-muted-foreground">
              API 키 · 비밀번호처럼 숨길 값입니다. 저장한 뒤에는 다시 볼 수 없습니다.
            </span>
          </span>
        </label>

        <div class="flex flex-col gap-2">
          <label for="env-value" class="font-bold">값</label>
          <!-- 비밀정보는 화면에 글자를 보여 주지 않고, 브라우저가 기억하지 않게 합니다. -->
          <Input
            v-if="secret"
            id="env-value"
            v-model="value"
            type="password"
            autocomplete="new-password"
            spellcheck="false"
            :placeholder="editingSecret ? '새 값을 입력해 주세요' : ''"
            :aria-invalid="valueError ? true : undefined"
            class="h-10 font-mono"
          />
          <Textarea
            v-else
            id="env-value"
            v-model="value"
            spellcheck="false"
            :aria-invalid="valueError ? true : undefined"
            class="min-h-20 font-mono text-body"
          />
          <p v-if="valueError" class="text-caption text-danger">{{ valueError }}</p>
        </div>

        <div v-if="errorMessage" role="alert" class="text-caption text-danger">
          <p>{{ errorMessage }}</p>
          <ul v-if="errorReasons.length" class="list-disc pl-5">
            <li v-for="reason in errorReasons" :key="reason">{{ reason }}</li>
          </ul>
        </div>
      </form>

      <DialogFooter>
        <Button variant="outline" @click="open = false">취소</Button>
        <Button type="submit" form="app-env-form" :disabled="submitting">
          {{ submitting ? '저장하고 있습니다' : '저장' }}
        </Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
