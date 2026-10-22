<script setup lang="ts">
import { ref, watch } from 'vue'
import { CopyIcon, SparklesIcon } from '@lucide/vue'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'

// 새 앱은 포털이 아니라 AI 코딩 도구의 기획 스킬(gscode-plan)이 GSCode MCP(create_project)로 만듭니다(ADR 0019).
const open = defineModel<boolean>('open', { required: true })

const START_PROMPT =
  'GSCode 기획 스킬로 새 앱을 기획하고 싶어. 비슷한 앱이 있는지 먼저 찾아보고, ' +
  '기획이 정리되면 서비스 주소를 확인한 뒤 내 동의를 받아 프로젝트를 만들어 줘. 만들고 싶은 앱: '

const copied = ref(false)

watch(open, (isOpen) => {
  if (isOpen) copied.value = false
})

async function copyPrompt() {
  await navigator.clipboard.writeText(START_PROMPT)
  copied.value = true
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="text-body sm:max-w-xl">
      <DialogHeader>
        <DialogTitle class="text-card-title font-bold"
          >새 앱은 Codex · Claude Code에서 만듭니다</DialogTitle
        >
        <DialogDescription class="text-caption">
          GSCode 플러그인의 기획 스킬이 아이디어를 기획서로 정리하고, 동의하면 프로젝트와 GitLab
          저장소를 만듭니다. 만든 앱은 이 대시보드에 바로 나타납니다.
        </DialogDescription>
      </DialogHeader>

      <ol class="flex flex-col gap-4">
        <li class="flex flex-col gap-2">
          <span class="font-bold">1. GSCode 플러그인 설치</span>
          <span class="text-caption text-muted-foreground">
            처음 한 번만 합니다. 설치한 뒤 플러그인 설정에 연결 키를 넣습니다.
          </span>
          <div class="flex flex-col gap-1 text-caption">
            <span class="text-muted-foreground">Claude Code</span>
            <code class="block rounded bg-code px-2 py-1 break-all text-code-foreground">
              claude plugin marketplace add &lt;plugins 폴더&gt; &amp;&amp; claude plugin install
              gscode@gscode
            </code>
            <span class="text-muted-foreground">Codex</span>
            <code class="block rounded bg-code px-2 py-1 break-all text-code-foreground">
              codex plugin marketplace add &lt;plugins 폴더&gt;
            </code>
            <span class="text-muted-foreground"
              >Codex는 실행한 뒤 /plugins에서 GSCode를 설치합니다.</span
            >
          </div>
        </li>
        <li class="flex flex-col gap-2">
          <span class="font-bold">2. 기획 스킬로 시작</span>
          <div class="flex flex-col gap-2 rounded-lg bg-muted p-4">
            <div class="flex items-center justify-between gap-2">
              <span class="flex items-center gap-1 text-caption text-muted-foreground">
                <SparklesIcon class="size-3.5" aria-hidden="true" />Codex · Claude Code에 입력
              </span>
              <Button variant="outline" size="sm" @click="copyPrompt">
                <CopyIcon aria-hidden="true" />
                {{ copied ? '복사했습니다' : '복사' }}
              </Button>
            </div>
            <p>
              {{ START_PROMPT }}<span class="text-muted-foreground">(만들고 싶은 앱 설명)</span>
            </p>
          </div>
        </li>
        <li class="flex flex-col gap-1">
          <span class="font-bold">3. 저장소 초대 수락</span>
          <span class="text-caption text-muted-foreground">
            프로젝트가 만들어지면 회사 메일로 GitLab 저장소 초대가 옵니다. 수락한 뒤 Codex · Claude
            Code에서 구현과 확인용 배포를 이어 갑니다.
          </span>
        </li>
      </ol>

      <DialogFooter>
        <Button @click="open = false">확인</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
