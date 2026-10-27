<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { DownloadIcon, ExternalLinkIcon, LoaderCircleIcon, SparklesIcon } from '@lucide/vue'
import { ApiError } from '@/api/http'
import { downloadStarter } from '@/api/plugin'
import { clientName, planLaunchUrl, type LauncherClient } from '@/lib/launcher'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Checkbox } from '@/components/ui/checkbox'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import ManualPluginGuideDialog from './ManualPluginGuideDialog.vue'
import AiClientSelector from './AiClientSelector.vue'

const open = defineModel<boolean>('open', { required: true })
const appIdea = ref('')
const saveOnly = ref(false)
const requestId = ref(crypto.randomUUID())
const requested = ref(false)
const downloading = ref(false)
const downloaded = ref(false)
const includeDocker = ref(false)
const errorMessage = ref('')
const manualOpen = ref(false)
const client = ref<LauncherClient>('codex')
watch([client, includeDocker], () => {
  downloaded.value = false
})
const toolName = computed(() => clientName(client.value))
const installerName = computed(() =>
  client.value === 'claude' ? 'Install-GSCode-Claude.cmd' : 'Install-GSCode-Codex.cmd',
)
const launchUrl = computed(() => {
  try {
    return planLaunchUrl(appIdea.value, requestId.value, saveOnly.value, client.value)
  } catch {
    return ''
  }
})

watch([appIdea, saveOnly, client], () => {
  requestId.value = crypto.randomUUID()
  requested.value = false
})
watch(open, (value) => {
  if (value) {
    requestId.value = crypto.randomUUID()
    requested.value = false
    errorMessage.value = ''
  }
})

async function download() {
  if (downloading.value) return
  errorMessage.value = ''
  downloading.value = true
  try {
    const selected = client.value
    const docker = includeDocker.value
    await downloadStarter(selected, docker)
    downloaded.value = client.value === selected && includeDocker.value === docker
  } catch (error) {
    errorMessage.value =
      error instanceof ApiError
        ? error.message
        : '설치 파일을 받지 못했어요. 잠시 후 다시 시도해 주세요.'
  } finally {
    downloading.value = false
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="max-h-[85dvh] overflow-y-auto text-body sm:max-w-xl">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold">어떤 앱을 만들고 싶으세요?</DialogTitle>
        <DialogDescription>
          앱을 설명하면 {{ toolName }} 데스크톱 앱이 열려요. 준비된 문구를 전송하면 질문하며 기획을
          도와줘요.
        </DialogDescription>
      </DialogHeader>
      <div class="flex flex-col gap-3">
        <AiClientSelector v-model="client" />
        <label for="gscode-app-idea" class="font-bold">만들고 싶은 앱</label>
        <Input
          id="gscode-app-idea"
          v-model="appIdea"
          maxlength="500"
          placeholder="예: 월별 매출과 부서별 실적을 비교하는 대시보드"
        />
        <label class="flex items-center gap-2 text-caption">
          <Checkbox :model-value="saveOnly" @update:model-value="saveOnly = $event === true" />
          지금은 프로젝트 생성 없이 기획만 저장할게요
        </label>
        <Button v-if="launchUrl" as-child size="lg">
          <a :href="launchUrl" @click="requested = true"
            ><SparklesIcon aria-hidden="true" />{{ toolName }}에서 기획 시작</a
          >
        </Button>
        <Button v-else size="lg" disabled
          ><SparklesIcon aria-hidden="true" />{{ toolName }}에서 기획 시작</Button
        >
        <p v-if="requested" role="status" class="rounded-lg bg-muted p-3 text-caption">
          시작 도우미를 열도록 요청했어요. 브라우저에서 열기 확인이 나오면 허용해 주세요.
          {{ toolName }} 앱이 열리면 준비된 문구를 전송해 주세요. 앱이 열리지 않으면 아래 설치
          안내를 확인해 주세요.
        </p>
        <p class="text-caption text-muted-foreground">
          기획을 확인한 뒤 동의해야 프로젝트가 만들어져요. 로그인·연결 동의 화면이 나오면 직접
          진행해 주세요.
        </p>
      </div>
      <div class="flex flex-col gap-3 rounded-lg border p-4">
        <p class="font-bold">처음 사용하시나요?</p>
        <p class="text-caption text-muted-foreground">
          시작 도우미를 처음 한 번만 실행해 주세요. {{ toolName }} 앱과 Git이 없으면
          다운로드·설치하고, GSCode 플러그인과 연결도 준비해 줘요. 이미 설치된 프로그램은 그대로
          사용해요. 다운로드한 설치 파일을 실행하면 선택한 도구의 설치가 바로 시작돼요.
        </p>
        <label class="flex items-center gap-2 text-caption">
          <Checkbox
            :model-value="includeDocker"
            @update:model-value="includeDocker = $event === true"
          />
          Docker도 함께 준비하기 (앱 로컬 실행용)
        </label>
        <Button variant="outline" :disabled="downloading" @click="download">
          <LoaderCircleIcon v-if="downloading" class="animate-spin" aria-hidden="true" />
          <DownloadIcon v-else aria-hidden="true" />
          {{ downloading ? '파일 준비 중' : `${toolName} 설치 파일 다운로드` }}
        </Button>
        <p :role="downloaded ? 'status' : undefined" class="text-caption">
          {{
            downloaded
              ? '방금 받은 ZIP 파일을 새 폴더에 풀고'
              : '다운로드 후 ZIP 파일을 새 폴더에 풀고'
          }}
          <strong>{{ installerName }}</strong
          >를 실행하세요. 설치가 끝나면 위의 기획 시작 버튼을 눌러 주세요.
        </p>
        <p v-if="errorMessage" role="alert" class="text-caption text-destructive">
          {{ errorMessage }}
        </p>
      </div>
      <details class="rounded-lg border p-4 text-caption">
        <summary class="cursor-pointer font-bold">
          실행되지 않거나 다른 도구를 사용하시나요?
        </summary>
        <div class="mt-3 flex flex-col gap-3 text-muted-foreground">
          <p>
            도우미 설치 파일을 다시 실행해 보세요. 필요한 프로그램을 확인하고 설치가 끝나면 이어서
            준비해요. 설치·동의 화면이 나오면 진행해 주세요.
          </p>
          <p>
            회사 PC에서 설치가 차단되면 담당자에게 문의해 주세요. 직접 설정하려면 아래 안내를 이용해
            주세요.
          </p>
          <Button variant="outline" @click="manualOpen = true"
            ><ExternalLinkIcon aria-hidden="true" />직접 설치·시작 안내</Button
          >
        </div>
      </details>
      <DialogFooter><Button variant="outline" @click="open = false">닫기</Button></DialogFooter>
    </DialogContent>
  </Dialog>
  <ManualPluginGuideDialog v-model:open="manualOpen" :initial-client="client" />
</template>
