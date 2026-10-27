<script setup lang="ts">
import { computed } from 'vue'
import { parseMarkdown } from '@/lib/markdown'
import { cn } from '@/lib/utils'

// 규칙 본문을 AI가 받는 Markdown 그대로 읽기 좋게 보여 줍니다. v-html 없이 블록마다 요소를 만듭니다.
const props = defineProps<{
  source: string
}>()

const blocks = computed(() => parseMarkdown(props.source))
</script>

<template>
  <div class="flex flex-col gap-2 text-body leading-relaxed">
    <template v-for="(block, index) in blocks" :key="index">
      <p v-if="block.type === 'heading'" class="font-bold">
        <template v-for="(inline, i) in block.inlines" :key="i">
          <code v-if="inline.type === 'code'" class="rounded bg-muted px-1 text-caption">{{
            inline.text
          }}</code>
          <strong v-else-if="inline.type === 'strong'">{{ inline.text }}</strong>
          <template v-else>{{ inline.text }}</template>
        </template>
      </p>
      <p v-else-if="block.type === 'paragraph'">
        <template v-for="(inline, i) in block.inlines" :key="i">
          <code v-if="inline.type === 'code'" class="rounded bg-muted px-1 text-caption">{{
            inline.text
          }}</code>
          <strong v-else-if="inline.type === 'strong'">{{ inline.text }}</strong>
          <template v-else>{{ inline.text }}</template>
        </template>
      </p>
      <component
        :is="block.ordered ? 'ol' : 'ul'"
        v-else-if="block.type === 'list'"
        :class="cn('flex flex-col gap-1 pl-5', block.ordered ? 'list-decimal' : 'list-disc')"
      >
        <li v-for="(item, itemIndex) in block.items" :key="itemIndex">
          <template v-for="(inline, i) in item" :key="i">
            <code v-if="inline.type === 'code'" class="rounded bg-muted px-1 text-caption">{{
              inline.text
            }}</code>
            <strong v-else-if="inline.type === 'strong'">{{ inline.text }}</strong>
            <template v-else>{{ inline.text }}</template>
          </template>
        </li>
      </component>
      <pre
        v-else-if="block.type === 'code'"
        class="overflow-x-auto rounded-lg bg-muted p-3 text-caption leading-normal"
      ><code>{{ block.text }}</code></pre>
    </template>
  </div>
</template>
