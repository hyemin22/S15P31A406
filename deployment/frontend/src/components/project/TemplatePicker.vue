<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { AppCategory } from '@/api/project'
import type { Template } from '@/api/template'

// 새 앱 만들기와 프로젝트 이관이 함께 쓰는 템플릿(배포 방식) 선택입니다.
const props = defineProps<{
  templates: Template[]
  category: AppCategory
  /** 처음 고를 템플릿. 이관할 때 지금 템플릿을 넘깁니다. 주지 않으면 분류에 맞는 템플릿을 추천해 고릅니다. */
  initialTemplateId?: number
}>()

const templateId = defineModel<number | null>({ required: true })

// 템플릿 설명이 없을 때 보여 줄 기본 설명. 템플릿 이름은 gscode.yaml의 type과 같습니다.
const TEMPLATE_FALLBACKS: Record<string, string> = {
  frontend: '차트·표 조회 화면, 읽기 전용 페이지 (Vue 3 · Nginx)',
  fullstack: '입력·저장이 있는 업무 앱 (Vue 3 · Spring Boot)',
}

/** 사용자가 템플릿을 직접 고르면(또는 처음 템플릿이 정해져 있으면) 추천을 따라 바꾸지 않습니다. */
const touched = ref(props.initialTemplateId !== undefined)

/**
 * 대시보드는 조회 화면용 frontend, 그 밖(입력·신청 등)은 저장이 필요할 수 있어 fullstack을 추천합니다.
 * 사용 데이터는 공개 요청 때마다 고르므로 추천에 쓰지 않습니다.
 */
const recommended = computed(() => {
  const wanted = props.category === 'DASHBOARD' ? 'frontend' : 'fullstack'
  return props.templates.find((template) => template.name === wanted) ?? props.templates[0] ?? null
})

watch(
  [recommended, () => props.initialTemplateId],
  ([template, initial]) => {
    if (initial !== undefined && templateId.value === null) templateId.value = initial
    else if (!touched.value && template) templateId.value = template.templateId
  },
  { immediate: true },
)

function select(value: unknown) {
  touched.value = true
  templateId.value = Number(value)
}

function describe(template: Template): string {
  return template.description ?? TEMPLATE_FALLBACKS[template.name] ?? ''
}
</script>

<template>
  <p v-if="templates.length === 0" class="x-fc--secondary">고를 수 있는 템플릿이 없습니다.</p>
  <div v-else class="template-picker" role="radiogroup" aria-label="템플릿">
    <!-- 카드 어디를 눌러도 고르게 하고, 키보드는 안쪽 라디오가 맡습니다. -->
    <div
      v-for="template in templates"
      :key="template.templateId"
      class="template-picker__choice"
      :class="{ 'template-picker__choice--selected': templateId === template.templateId }"
      @click="select(template.templateId)"
    >
      <x-radio
        :id="`template-${template.templateId}`"
        :model-value="templateId"
        name="template"
        :value="template.templateId"
        :description="describe(template)"
        @update:model-value="select"
      >
        <span class="template-picker__name">
          {{ template.name }}
          <x-badge
            v-if="recommended?.templateId === template.templateId"
            color="primary"
            size="small"
          >
            추천
          </x-badge>
        </span>
      </x-radio>
    </div>
  </div>
</template>

<style scoped>
.template-picker {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.template-picker__choice {
  padding: var(--x-spacing-md) var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
  cursor: pointer;
}
.template-picker__choice--selected {
  border-color: var(--x-color-border-primary);
  background: var(--x-color-bg-primary-tint);
}
.template-picker__name {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-sm);
  font-weight: 500;
}
</style>
