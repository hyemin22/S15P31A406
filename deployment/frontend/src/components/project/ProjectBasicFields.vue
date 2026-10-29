<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { CheckIcon, LoaderCircle } from '@lucide/vue'
import type { AppCategory, DomainCheck, DomainUnavailableReason } from '@/api/project'
import { APP_CATEGORY_LABELS, checkDomain } from '@/api/project'
import { ApiError } from '@/api/http'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import { Textarea } from '@/components/ui/textarea'

// 새 앱 만들기(PRJ-02)와 프로젝트 이관이 함께 쓰는 기본 정보 입력란입니다.
const props = defineProps<{
  /** 이 도메인은 확인하지 않고 쓸 수 있다고 봅니다. 이관할 때 지금 프로젝트의 도메인을 그대로 쓰는 경우입니다. */
  keepDomain?: string
}>()

const name = defineModel<string>('name', { required: true })
const domain = defineModel<string>('domain', { required: true })
const description = defineModel<string>('description', { required: true })
const category = defineModel<AppCategory>('category', { required: true })
/** 지금 입력한 도메인을 쓸 수 있으면 true입니다. 확인하는 동안은 false입니다. */
const domainOk = defineModel<boolean>('domainOk', { default: false })

const NAME_MAX_LENGTH = 100
const DESCRIPTION_MAX_LENGTH = 2000
// 입력을 멈추고 이만큼 지나면 서비스 주소를 쓸 수 있는지 확인합니다.
const DOMAIN_CHECK_DELAY_MS = 400

const DOMAIN_REASONS: Record<DomainUnavailableReason, string> = {
  INVALID_FORMAT:
    '영문 소문자로 시작해 영문 소문자·숫자·하이픈으로 3~30자를 써 주세요. 하이픈으로 끝날 수 없습니다.',
  RESERVED: '플랫폼이 쓰는 이름이거나 -dev로 끝나서 쓸 수 없습니다.',
  DUPLICATED: '이미 다른 앱이 쓰고 있습니다.',
}

const domainCheck = ref<DomainCheck | null>(null)
const domainChecking = ref(false)
const domainError = ref('')
let domainTimer: ReturnType<typeof setTimeout> | undefined
let domainGeneration = 0

watch(
  domain,
  (value) => {
    clearTimeout(domainTimer)
    domainCheck.value = null
    domainError.value = ''
    domainOk.value = false
    const version = ++domainGeneration
    if (value === '' || value === props.keepDomain) {
      domainChecking.value = false
      domainOk.value = value !== ''
      return
    }
    domainChecking.value = true
    domainTimer = setTimeout(async () => {
      try {
        const result = await checkDomain(value)
        if (version !== domainGeneration) return
        domainCheck.value = result
        domainOk.value = result.available && result.domain === domain.value
      } catch (error) {
        if (version === domainGeneration) {
          domainError.value =
            error instanceof ApiError ? error.message : '서비스 주소를 확인하지 못했습니다.'
        }
      } finally {
        if (version === domainGeneration) domainChecking.value = false
      }
    }, DOMAIN_CHECK_DELAY_MS)
  },
  { immediate: true },
)

onBeforeUnmount(() => clearTimeout(domainTimer))
</script>

<template>
  <!-- 설명은 라벨 옆이 아니라 라벨 아래 줄에 둡니다(공개 요청 화면과 같은 규칙). -->
  <div class="flex flex-col gap-2">
    <div class="flex flex-col gap-0.5">
      <label for="app-name" class="font-bold">앱 이름</label>
      <p id="app-name-help" class="text-caption text-muted-foreground">
        앱 스토어와 앱 만들기에 보이는 이름입니다
      </p>
    </div>
    <Input
      id="app-name"
      v-model="name"
      :maxlength="NAME_MAX_LENGTH"
      placeholder="예: 유류 재고 대시보드"
      aria-describedby="app-name-help"
      class="h-10"
    />
  </div>

  <div class="flex flex-col gap-2">
    <div class="flex flex-col gap-0.5">
      <label for="app-domain" class="font-bold">서비스 주소</label>
      <p id="app-domain-help" class="text-caption text-muted-foreground">
        만든 뒤에는 바꿀 수 없습니다
      </p>
    </div>
    <div class="flex items-center gap-2">
      <Input
        id="app-domain"
        v-model.trim="domain"
        :maxlength="30"
        autocomplete="off"
        spellcheck="false"
        placeholder="oil-stock"
        :aria-invalid="(domainCheck !== null && !domainCheck.available) || undefined"
        aria-describedby="app-domain-help app-domain-status"
        class="h-10 max-w-[280px]"
      />
      <span class="text-muted-foreground">.gscode.co.kr</span>
    </div>
    <div id="app-domain-status" aria-live="polite" class="text-caption">
      <span v-if="domainChecking" class="flex items-center gap-1 text-muted-foreground">
        <LoaderCircle class="size-3.5 animate-spin" aria-hidden="true" />확인하고 있습니다
      </span>
      <span v-else-if="domainError" class="text-danger">{{ domainError }}</span>
      <span v-else-if="keepDomain && domain === keepDomain" class="text-muted-foreground">
        지금 서비스 주소를 그대로 씁니다.
      </span>
      <template v-else-if="domainCheck">
        <span v-if="domainCheck.available" class="flex flex-col gap-0.5">
          <span class="flex items-center gap-1 font-medium text-success">
            <CheckIcon class="size-3.5" aria-hidden="true" />쓸 수 있습니다
          </span>
          <span class="text-muted-foreground">
            서비스 {{ domainCheck.serviceUrl }} · 확인용 {{ domainCheck.devServiceUrl }}
          </span>
        </span>
        <span v-else class="text-danger">
          {{ domainCheck.reason ? DOMAIN_REASONS[domainCheck.reason] : '쓸 수 없습니다.' }}
        </span>
      </template>
      <span v-else class="text-muted-foreground">
        영문 소문자·숫자·하이픈 3~30자, 영문 소문자로 시작합니다.
      </span>
    </div>
  </div>

  <div class="flex flex-col gap-2">
    <label for="app-description" class="font-bold">
      설명
      <span class="text-caption font-normal text-muted-foreground">선택</span>
    </label>
    <Textarea
      id="app-description"
      v-model="description"
      :maxlength="DESCRIPTION_MAX_LENGTH"
      placeholder="누가 무엇을 하려고 쓰는 앱인지 적어 주세요."
      class="min-h-24 text-body"
    />
  </div>

  <fieldset class="flex flex-col gap-2">
    <legend class="mb-1 font-bold">분류</legend>
    <RadioGroup v-model="category" class="flex flex-wrap gap-4">
      <label
        v-for="(label, value) in APP_CATEGORY_LABELS"
        :key="value"
        :for="`category-${value}`"
        class="flex cursor-pointer items-center gap-2"
      >
        <RadioGroupItem :id="`category-${value}`" :value="value" />
        {{ label }}
      </label>
    </RadioGroup>
  </fieldset>
</template>
