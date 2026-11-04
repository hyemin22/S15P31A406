<script setup lang="ts">
// 이 저장소 추가: GSC X 첨부파일 읽기 표. 파일명을 누르면 download 이벤트를 보내고, 실제 내려받기(인증 헤더 등)는 화면이 합니다.
import XButton from './XButton.vue'
import XTable from './XTable.vue'
import { formatFileSize, type XFileItem } from './shared'
import type { XTableColumn } from './table'

withDefaults(
  defineProps<{
    files: XFileItem[]
    /** 빈 목록 문구 */
    placeholder?: string
  }>(),
  { placeholder: '첨부 파일이 없습니다.' },
)
const emit = defineEmits<{ download: [file: XFileItem] }>()

const COLUMNS: XTableColumn[] = [
  { key: 'name', label: '파일명' },
  { key: 'size', label: '파일크기', width: '160px', align: 'center', nowrap: true },
]
</script>

<template>
  <XTable
    class="x-file-downloader"
    :columns="COLUMNS"
    :rows="files"
    row-key="key"
    grid
    :empty-text="placeholder"
    caption="첨부 파일"
  >
    <template #cell-name="{ row }">
      <XButton
        shape="hyperlink"
        class="x-file-downloader__name"
        :text="(row as XFileItem).name"
        @click="emit('download', row as XFileItem)"
      />
    </template>
    <template #cell-size="{ row }">{{ formatFileSize((row as XFileItem).size) }}</template>
  </XTable>
</template>

<style>
.x-file-downloader {
  flex: 1;
  width: 100%;
  min-width: 0;
}
.x-file-downloader__name {
  justify-content: flex-start;
  font-size: 13px;
  text-align: left;
  white-space: normal;
  word-break: break-all;
}
</style>
