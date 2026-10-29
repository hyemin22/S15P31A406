<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import type { AppCategory, DomainCheck, DomainUnavailableReason } from '@/api/project'
import { APP_CATEGORY_LABELS, checkDomain } from '@/api/project'
import { ApiError } from '@/api/http'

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
  <!-- 설명은 라벨 옆이 아니라 입력란 아래 줄에 두고 입력란과 잇습니다(공개 요청 화면과 같은 규칙). -->
  <div class="basic-field">
    <x-input-label for="app-name">앱 이름</x-input-label>
    <x-text-field
      id="app-name"
      v-model="name"
      :maxlength="NAME_MAX_LENGTH"
      placeholder="예: 유류 재고 대시보드"
      helper-text="앱 스토어와 앱 만들기에 보이는 이름입니다"
    />
  </div>

  <div class="basic-field">
    <x-input-label for="app-domain">서비스 주소</x-input-label>
    <div class="basic-field__domain">
      <x-text-field
        id="app-domain"
        v-model.trim="domain"
        class="basic-field__domain-input"
        :maxlength="30"
        autocomplete="off"
        spellcheck="false"
        placeholder="oil-stock"
        helper-text="만든 뒤에는 바꿀 수 없습니다"
        :aria-invalid="domainCheck !== null && !domainCheck.available ? 'true' : undefined"
      />
      <span class="basic-field__suffix x-fc--secondary">.gscode.co.kr</span>
    </div>
    <div id="app-domain-status" aria-live="polite" class="hp-fs--sm">
      <span v-if="domainChecking" class="basic-field__status x-fc--secondary">
        <x-icon icon="loading-01" size="xs" />확인하고 있습니다
      </span>
      <span v-else-if="domainError" class="x-fc--error">{{ domainError }}</span>
      <span v-else-if="keepDomain && domain === keepDomain" class="x-fc--secondary">
        지금 서비스 주소를 그대로 씁니다.
      </span>
      <template v-else-if="domainCheck">
        <span v-if="domainCheck.available" class="basic-field__available">
          <span class="basic-field__status x-fc--success hp-fw--medium">
            <x-icon icon="check" size="xs" />쓸 수 있습니다
          </span>
          <span class="x-fc--secondary">
            서비스 {{ domainCheck.serviceUrl }} · 확인용 {{ domainCheck.devServiceUrl }}
          </span>
        </span>
        <span v-else class="x-fc--error">
          {{ domainCheck.reason ? DOMAIN_REASONS[domainCheck.reason] : '쓸 수 없습니다.' }}
        </span>
      </template>
      <span v-else class="x-fc--secondary">
        영문 소문자·숫자·하이픈 3~30자, 영문 소문자로 시작합니다.
      </span>
    </div>
  </div>

  <div class="basic-field">
    <x-input-label for="app-description">
      설명<span class="label-optional x-fc--hint hp-fs--sm">선택</span>
    </x-input-label>
    <x-text-area
      id="app-description"
      v-model="description"
      :rows="4"
      :maxlength="DESCRIPTION_MAX_LENGTH"
      placeholder="누가 무엇을 하려고 쓰는 앱인지 적어 주세요."
    />
  </div>

  <fieldset class="basic-field basic-field__fieldset">
    <legend class="basic-field__legend">분류</legend>
    <div class="basic-field__radios" role="radiogroup" aria-label="분류">
      <x-radio
        v-for="(label, value) in APP_CATEGORY_LABELS"
        :id="`category-${value}`"
        :key="value"
        v-model="category"
        name="app-category"
        :value="value"
        :text="label"
      />
    </div>
  </fieldset>
</template>

<style scoped>
.label-optional {
  margin-left: var(--x-spacing-xs);
}
.basic-field {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
}
.basic-field__domain {
  display: flex;
  align-items: flex-start;
  gap: var(--x-spacing-sm);
}
.basic-field__domain-input {
  max-width: 280px;
}
.basic-field__suffix {
  line-height: var(--x-size-base-sm-md);
}
.basic-field__status {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.basic-field__available {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-2xs);
}
.basic-field__fieldset {
  min-width: 0;
  margin: 0;
  padding: 0;
  border: 0;
}
.basic-field__legend {
  margin-bottom: var(--x-spacing-xs);
  padding: 0;
  color: var(--x-color-fg-secondary);
  font-weight: 500;
}
.basic-field__radios {
  display: flex;
  flex-wrap: wrap;
  gap: var(--x-spacing-lg);
}
</style>
