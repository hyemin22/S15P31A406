<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { ArrowDownToLineIcon, CopyIcon } from '@lucide/vue'
import { getBuildLog, type BuildLog } from '@/api/deployment'
import { ApiError } from '@/api/http'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'

/**
 * 실패한 확인용 배포의 빌드 로그(DEP-10)를 창으로 보여 줍니다. 창을 열 때마다 받아 오고, 끝부분(오류가 있는 곳)부터 보이게 맨 아래로 내립니다.
 * 창을 여는 버튼은 trigger 슬롯에 넣습니다.
 */
const props = defineProps<{
  deploymentId: string
}>()

const loading = ref(false)
const error = ref('')
const buildLog = ref<BuildLog | null>(null)
const copied = ref(false)
const logBox = ref<HTMLPreElement | null>(null)

async function load() {
  loading.value = true
  error.value = ''
  copied.value = false
  try {
    buildLog.value = await getBuildLog(props.deploymentId)
    loading.value = false
    await nextTick()
    scrollToBottom()
  } catch (cause) {
    buildLog.value = null
    error.value =
      cause instanceof ApiError
        ? cause.message
        : '빌드 로그를 불러오지 못했습니다. 다시 시도해 주세요.'
  } finally {
    loading.value = false
  }
}

function scrollToBottom() {
  const box = logBox.value
  if (box) box.scrollTop = box.scrollHeight
}

async function copy() {
  if (!buildLog.value) return
  await navigator.clipboard.writeText(buildLog.value.log)
  copied.value = true
}

function onOpenChange(open: boolean) {
  if (open) void load()
}
</script>

<template>
  <Dialog @update:open="onOpenChange">
    <DialogTrigger as-child>
      <slot name="trigger" />
    </DialogTrigger>
    <DialogContent class="flex max-h-[85dvh] flex-col text-body sm:max-w-3xl">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">빌드 로그</DialogTitle>
        <DialogDescription class="text-caption">
          확인용 배포가 실패한 빌드의 로그입니다. 오류는 보통 끝부분에 있습니다.
        </DialogDescription>
      </DialogHeader>
      <p v-if="loading" role="status" class="text-caption text-muted-foreground">
        빌드 로그를 불러오는 중입니다.
      </p>
      <div v-else-if="error" class="flex flex-col items-start gap-2">
        <p role="alert" class="text-caption text-danger">{{ error }}</p>
        <Button variant="outline" size="sm" @click="load">다시 시도</Button>
      </div>
      <template v-else-if="buildLog">
        <p v-if="buildLog.truncated" class="text-caption text-muted-foreground">
          로그가 길어 뒷부분만 보여 줍니다.
        </p>
        <pre
          ref="logBox"
          data-testid="build-log"
          tabindex="0"
          aria-label="빌드 로그 내용"
          class="max-h-[60dvh] min-h-0 overflow-auto rounded-lg bg-muted p-3 font-mono text-caption whitespace-pre"
          >{{ buildLog.log || '로그가 비어 있습니다.' }}</pre>
      </template>
      <DialogFooter class="sm:items-center">
        <template v-if="buildLog && !loading && !error">
          <Button variant="outline" size="sm" class="sm:mr-auto" @click="scrollToBottom">
            <ArrowDownToLineIcon aria-hidden="true" />맨 아래로
          </Button>
          <Button variant="outline" size="sm" @click="copy">
            <CopyIcon aria-hidden="true" />{{ copied ? '복사했습니다' : '복사' }}
          </Button>
        </template>
        <DialogClose as-child>
          <Button variant="outline" size="sm">닫기</Button>
        </DialogClose>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
