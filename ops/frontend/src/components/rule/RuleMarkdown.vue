<script setup lang="ts">
import { computed } from 'vue'
import { parseMarkdown } from '@/lib/markdown'

// 규칙 본문을 AI가 받는 Markdown 그대로 읽기 좋게 보여 줍니다. v-html 없이 블록마다 요소를 만듭니다.
const props = defineProps<{
  source: string
}>()

const blocks = computed(() => parseMarkdown(props.source))
</script>

<template>
  <div class="rule-markdown">
    <template v-for="(block, index) in blocks" :key="index">
      <p v-if="block.type === 'heading'" class="rule-markdown__heading">
        <template v-for="(inline, i) in block.inlines" :key="i">
          <code v-if="inline.type === 'code'" class="rule-markdown__code">{{ inline.text }}</code>
          <strong v-else-if="inline.type === 'strong'">{{ inline.text }}</strong>
          <template v-else>{{ inline.text }}</template>
        </template>
      </p>
      <p v-else-if="block.type === 'paragraph'">
        <template v-for="(inline, i) in block.inlines" :key="i">
          <code v-if="inline.type === 'code'" class="rule-markdown__code">{{ inline.text }}</code>
          <strong v-else-if="inline.type === 'strong'">{{ inline.text }}</strong>
          <template v-else>{{ inline.text }}</template>
        </template>
      </p>
      <component
        :is="block.ordered ? 'ol' : 'ul'"
        v-else-if="block.type === 'list'"
        class="rule-markdown__list"
        :class="block.ordered ? 'rule-markdown__list--ordered' : 'rule-markdown__list--bullet'"
      >
        <li v-for="(item, itemIndex) in block.items" :key="itemIndex">
          <template v-for="(inline, i) in item" :key="i">
            <code v-if="inline.type === 'code'" class="rule-markdown__code">{{ inline.text }}</code>
            <strong v-else-if="inline.type === 'strong'">{{ inline.text }}</strong>
            <template v-else>{{ inline.text }}</template>
          </template>
        </li>
      </component>
      <pre
        v-else-if="block.type === 'code'"
        class="rule-markdown__pre"
      ><code>{{ block.text }}</code></pre>
    </template>
  </div>
</template>

<style scoped>
.rule-markdown {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  line-height: 1.625;
}
.rule-markdown__heading {
  font-weight: 700;
}
.rule-markdown__code {
  padding: 0 var(--x-spacing-xs);
  border-radius: var(--x-radius-sm);
  background: var(--x-color-bg-tertiary);
  font-size: 12px;
}
.rule-markdown__list {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xs);
  padding-left: var(--x-spacing-lg-xl);
}
.rule-markdown__list--ordered {
  list-style: decimal;
}
.rule-markdown__list--bullet {
  list-style: disc;
}
.rule-markdown__pre {
  margin: 0;
  overflow-x: auto;
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-tertiary);
  font-size: 12px;
  line-height: 1.5;
}
</style>
