<script setup lang="ts">
// 이 저장소 추가: GSC X 첨부파일 표(파일찾기 · 끌어다 놓기). 서버에 올리지는 않고 고른 파일 목록(v-model)만 관리하며,
// 실제 올리기는 화면이 합니다. 붙여 넣기(스크린샷)는 화면이 받아 add()로 넘깁니다.
import { computed, ref } from 'vue'
import XButton from './XButton.vue'
import XTable from './XTable.vue'
import { formatFileSize, type XFileItem } from './shared'
import type { XTableColumn, XTableRowKey } from './table'

const props = withDefaults(
  defineProps<{
    /** 합계 상한(바이트). 넘게 되는 파일은 더하지 않고 reject('size')로 알립니다. */
    maxTotalBytes: number
    /** 고를 수 있는 확장자(소문자, 점 없이). 다른 파일은 reject('type')로 알립니다. 비우면 모두 받습니다. */
    extensions?: string[]
    /** 파일 고르기 창의 형식 거르기(input accept) */
    accept?: string
    /** 빈 목록 문구 */
    placeholder?: string
    disabled?: boolean
  }>(),
  {
    extensions: () => [],
    accept: undefined,
    placeholder: '첨부할 파일을 여기에 놓으세요.',
    disabled: false,
  },
)

const files = defineModel<XFileItem[]>({ default: () => [] })
const emit = defineEmits<{ reject: [file: File, reason: 'size' | 'type'] }>()

const COLUMNS: XTableColumn[] = [
  { key: 'name', label: '파일명' },
  { key: 'size', label: '파일크기', width: '160px', align: 'center', nowrap: true },
]

const input = ref<HTMLInputElement>()
const checked = ref<XTableRowKey[]>([])
const dragging = ref(false)
let sequence = 0

const total = computed(() => files.value.reduce((sum, item) => sum + item.size, 0))
/** 「 (사용량 / 상한)」. 앞 칸 띄움은 템플릿 줄바꿈이 지우지 않도록 글자에 넣습니다. */
const usage = computed(
  () => ` (${formatFileSize(total.value)} / ${formatFileSize(props.maxTotalBytes)})`,
)

function extensionOf(name: string): string {
  const dot = name.lastIndexOf('.')
  return dot < 0 ? '' : name.slice(dot + 1).toLowerCase()
}

/** 파일을 목록 끝에 더합니다. 형식이 다르거나 합계 상한을 넘게 되는 파일은 빼고 reject로 알립니다. */
function add(list: Iterable<File> | ArrayLike<File>) {
  if (props.disabled) return
  let sum = total.value
  const added: XFileItem[] = []
  for (const file of Array.from(list)) {
    if (props.extensions.length && !props.extensions.includes(extensionOf(file.name))) {
      emit('reject', file, 'type')
      continue
    }
    if (sum + file.size > props.maxTotalBytes) {
      emit('reject', file, 'size')
      continue
    }
    sum += file.size
    added.push({ key: `new-${++sequence}`, name: file.name, size: file.size, file })
  }
  if (added.length) files.value = [...files.value, ...added]
}

function onPick(event: Event) {
  const target = event.target as HTMLInputElement
  if (target.files) add(target.files)
  target.value = ''
}

function onDrop(event: DragEvent) {
  dragging.value = false
  if (event.dataTransfer?.files) add(event.dataTransfer.files)
}

function removeChecked() {
  files.value = files.value.filter((item) => !checked.value.includes(item.key))
  checked.value = []
}

defineExpose({ add })
</script>

<template>
  <div
    class="x-file-uploader"
    :class="{ 'x-file-uploader--dragging': dragging, 'x-file-uploader--disabled': disabled }"
    @dragover.prevent="dragging = !disabled"
    @dragleave="dragging = false"
    @drop.prevent="onDrop"
  >
    <div class="x-file-uploader__bar">
      <span class="x-file-uploader__count">
        총 <strong class="x-file-uploader__number">{{ files.length }}</strong>
        <span class="x-file-uploader__usage">{{ usage }}</span>
      </span>
      <div class="x-file-uploader__buttons">
        <XButton
          v-if="checked.length"
          size="small"
          text="빼기"
          :disabled="disabled"
          @click="removeChecked"
        />
        <XButton color="primary" text="파일찾기" :disabled="disabled" @click="input?.click()" />
      </div>
      <input
        ref="input"
        type="file"
        multiple
        class="sr-only"
        tabindex="-1"
        aria-label="첨부할 파일"
        :accept="accept"
        :disabled="disabled"
        @change="onPick"
      />
    </div>
    <XTable
      v-model:checked="checked"
      :columns="COLUMNS"
      :rows="files"
      row-key="key"
      checkbox
      grid
      :empty-text="placeholder"
      caption="첨부 파일"
    >
      <template #cell-size="{ row }">{{ formatFileSize((row as XFileItem).size) }}</template>
    </XTable>
  </div>
</template>

<style>
.x-file-uploader {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  width: 100%;
  min-width: 0;
  border-radius: var(--x-radius-sm);
}
.x-file-uploader--dragging {
  outline: var(--x-border-width-lg) dashed var(--x-color-border-primary);
  outline-offset: 2px;
}
.x-file-uploader__bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.x-file-uploader__count {
  font-size: 13px;
}
.x-file-uploader__number {
  font-weight: 600;
}
.x-file-uploader__usage {
  color: var(--x-color-fg-secondary);
}
.x-file-uploader__buttons {
  display: flex;
  gap: var(--x-spacing-xs);
}
</style>
