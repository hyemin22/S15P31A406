<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { AppCategory } from '@/api/project'
import type { Template } from '@/api/template'
import { cn } from '@/lib/utils'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'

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
  <p v-if="templates.length === 0" class="text-muted-foreground">고를 수 있는 템플릿이 없습니다.</p>
  <RadioGroup
    v-else
    :model-value="templateId === null ? undefined : String(templateId)"
    aria-label="템플릿"
    @update:model-value="select"
  >
    <label
      v-for="template in templates"
      :key="template.templateId"
      :for="`template-${template.templateId}`"
      :class="
        cn(
          'flex cursor-pointer items-start gap-3 rounded-lg border px-4 py-3',
          templateId === template.templateId && 'border-primary bg-primary/5',
        )
      "
    >
      <RadioGroupItem
        :id="`template-${template.templateId}`"
        :value="String(template.templateId)"
        class="mt-1"
      />
      <span class="flex min-w-0 flex-col gap-0.5">
        <span class="flex items-center gap-2 font-medium">
          {{ template.name }}
          <span
            v-if="recommended?.templateId === template.templateId"
            class="rounded bg-brand-soft px-1.5 text-caption text-brand"
          >
            추천
          </span>
        </span>
        <span class="text-caption text-muted-foreground">{{ describe(template) }}</span>
      </span>
    </label>
  </RadioGroup>
</template>
