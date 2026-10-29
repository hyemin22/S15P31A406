<script setup lang="ts">
import { computed, ref, watch } from 'vue'

const TOOL_ITEMS = [
  { value: 'codex', text: 'Codex' },
  { value: 'claude', text: 'Claude Code' },
]

const props = defineProps<{ initialClient?: 'codex' | 'claude' }>()
const open = defineModel<boolean>('open', { required: true })
const selectedTool = ref<'codex' | 'claude'>(props.initialClient ?? 'codex')
watch(open, (value) => {
  if (value) selectedTool.value = props.initialClient ?? 'codex'
})
const folderPath = ref('')
const copied = ref<string | null>(null)
const copyError = ref('')
const toolName = computed(() => (selectedTool.value === 'codex' ? 'Codex' : 'Claude Code'))

// 탐색기의 '경로 복사'가 붙인 큰따옴표를 제거하고 PowerShell 인자로 인용합니다.
const installCommand = computed(() => {
  const path = folderPath.value.trim().replace(/^"(.*)"$/, '$1')
  if (!path || /[\r\n]/.test(path)) return ''
  const quotedPath = "'" + path.replace(/'/g, "''") + "'"
  const cli = selectedTool.value === 'codex' ? 'codex' : 'claude'
  return cli + ' plugin marketplace add ' + quotedPath
})

const START_PROMPT =
  'GSCode 기획 스킬로 새 앱을 기획해줘. 질문을 하나씩 하면서 필요한 기능과 디자인, 사용할 자료를 함께 정리해줘. ' +
  '프로젝트는 내 동의를 받은 뒤에 만들어줘. 만들고 싶은 앱: '
const appIdea = ref('월별 매출과 부서별 실적을 비교하는 대시보드')
const startPrompt = computed(() => START_PROMPT + appIdea.value.trim())

watch([open, selectedTool, folderPath, appIdea], () => {
  copied.value = null
  copyError.value = ''
})

async function copyText(text: string, id: string) {
  copied.value = null
  copyError.value = ''
  try {
    await navigator.clipboard.writeText(text)
    copied.value = id
  } catch {
    copyError.value = '복사하지 못했어요. 아래 문장을 마우스로 선택한 뒤 Ctrl+C로 복사해 주세요.'
  }
}
</script>

<template>
  <x-modal v-model:open="open" size="large" title="AI와 대화하며 새 앱을 기획하세요">
    <p class="x-fc--tertiary hp-fs--sm">
      만들고 싶은 앱을 말하고 질문에 하나씩 답해 보세요. 기획만 저장할 수도 있고, 동의한 뒤
      프로젝트를 만들 수도 있어요.
    </p>

    <div class="guide__group">
      <p id="ai-tool-label" class="hp-fs--sm hp-fw--bold">어떤 AI 도구를 사용하시나요?</p>
      <x-segment-button
        :model-value="selectedTool"
        :items="TOOL_ITEMS"
        aria-labelledby="ai-tool-label"
        @update:model-value="selectedTool = $event as 'codex' | 'claude'"
      />
    </div>

    <ol class="guide__steps">
      <li class="guide__step">
        <div class="guide__step-head">
          <span class="hp-fw--bold">1. GSCode 설치하기</span>
          <span class="x-fc--secondary hp-fs--sm">처음 한 번만</span>
        </div>
        <p class="x-fc--secondary hp-fs--sm">
          이미 설치했다면 설치 안내를 접고 2번에서 기획을 시작하세요.
        </p>
        <details class="guide__details" open>
          <summary class="hp-fs--sm hp-fw--bold">처음이라면 설치부터 따라 하세요</summary>
          <div class="guide__details-body hp-fs--sm">
            <div class="guide__group">
              <p class="guide__icon-title hp-fw--bold">
                <x-icon icon="folder" />설치 폴더 위치 복사
              </p>
              <p class="x-fc--secondary">
                받은 GSCode 설치 파일의 압축을 풀고, 안에 있는 <strong>plugins</strong> 폴더를
                여세요. 그 안에 <strong>gscode</strong> 폴더가 보이면 맞는 위치예요.
              </p>
              <p class="x-fc--secondary">
                Windows 파일 탐색기 위쪽 주소 표시줄을 클릭하고, 폴더 주소를 복사해 아래에 붙여
                넣으세요. 설치 파일이 없다면 담당자에게 GSCode 설치 파일을 받아 주세요.
              </p>
              <x-input-label for="gscode-plugin-folder">설치 폴더 주소</x-input-label>
              <x-text-field
                id="gscode-plugin-folder"
                v-model="folderPath"
                placeholder="복사한 plugins 폴더 주소를 붙여 넣으세요"
                autocomplete="off"
                spellcheck="false"
                helper-text="예: C:\GSCode\plugins — 마지막이 gscode가 아닌 plugins인 주소를 넣으세요."
              />
            </div>

            <div class="guide__group">
              <p class="hp-fw--bold">Windows PowerShell에서 실행</p>
              <p class="x-fc--secondary">
                시작 메뉴에서 PowerShell을 열고, 아래 명령어를 복사해 붙여 넣은 뒤 Enter를 누르세요.
              </p>
              <div class="guide__box">
                <div class="guide__box-head">
                  <span class="hp-fw--medium">GSCode 설치 목록 등록</span>
                  <x-button
                    size="small"
                    :icon="copied === 'marketplace' ? 'check' : 'copy-01'"
                    :disabled="!installCommand"
                    aria-label="설치 목록 등록 명령어 복사"
                    :text="copied === 'marketplace' ? '복사됨' : '복사'"
                    @click="copyText(installCommand, 'marketplace')"
                  />
                </div>
                <code v-if="installCommand" class="guide__code">{{ installCommand }}</code>
                <p v-else class="x-fc--secondary">폴더 주소를 넣으면 복사할 명령어가 준비돼요.</p>
              </div>
            </div>

            <div v-if="selectedTool === 'codex'" class="guide__group">
              <p class="hp-fw--bold">Codex에서 GSCode 설치 완료하기</p>
              <p class="x-fc--secondary">
                목록 등록만으로는 설치가 끝나지 않아요. PowerShell에 codex를 입력해 실행한 뒤,
                <strong>Codex 대화 입력창</strong>에 아래 문구를 입력하세요.
              </p>
              <div class="guide__box guide__box--row">
                <code class="guide__code">/plugins</code>
                <x-button
                  size="small"
                  :icon="copied === 'plugins' ? 'check' : 'copy-01'"
                  aria-label="Codex 플러그인 목록 열기 문구 복사"
                  :text="copied === 'plugins' ? '복사됨' : '복사'"
                  @click="copyText('/plugins', 'plugins')"
                />
              </div>
              <p class="x-fc--secondary">
                목록에서 <strong>GSCode → 설치(Install)</strong>를 선택하세요.
              </p>
            </div>
            <div v-else class="guide__group">
              <p class="hp-fw--bold">Claude Code에 GSCode 설치 완료하기</p>
              <p class="x-fc--secondary">
                같은 PowerShell 창에서 아래 명령어를 한 번 더 실행하세요.
              </p>
              <div class="guide__box">
                <div class="guide__box-head">
                  <span class="hp-fw--medium">GSCode 설치</span>
                  <x-button
                    size="small"
                    :icon="copied === 'install' ? 'check' : 'copy-01'"
                    aria-label="Claude Code 설치 명령어 복사"
                    :text="copied === 'install' ? '복사됨' : '복사'"
                    @click="copyText('claude plugin install gscode@gscode', 'install')"
                  />
                </div>
                <code class="guide__code">claude plugin install gscode@gscode</code>
              </div>
            </div>
            <p class="x-fc--secondary">
              설치가 끝나면 {{ toolName }}에서 <strong>새 대화</strong>를 열어 주세요. 이미
              설치했다면 이 단계는 건너뛰어도 돼요.
            </p>
          </div>
        </details>
      </li>

      <li class="guide__step">
        <span class="hp-fw--bold">2. {{ toolName }} 대화창에서 기획 시작하기</span>
        <x-input-label for="gscode-manual-app-idea">
          어떤 앱을 만들고 싶으세요? 예시를 원하는 내용으로 바꿔 보세요.
        </x-input-label>
        <x-text-field id="gscode-manual-app-idea" v-model="appIdea" />
        <div class="guide__box">
          <div class="guide__box-head">
            <span class="guide__icon-title hp-fs--sm hp-fw--medium">
              <x-icon icon="stars-01" />{{ toolName }}에 붙여넣기
            </span>
            <x-button
              size="small"
              :icon="copied === 'prompt' ? 'check' : 'copy-01'"
              :disabled="!appIdea.trim()"
              aria-label="기획 시작 문구 복사"
              :text="copied === 'prompt' ? '복사됨' : '복사'"
              @click="copyText(startPrompt, 'prompt')"
            />
          </div>
          <p class="guide__prompt hp-fs--sm">{{ startPrompt }}</p>
        </div>
        <p class="x-fc--secondary hp-fs--sm">
          처음 연결할 때 로그인·연결 동의 화면이 나오면 진행해 주세요. 연결 키를 직접 입력할 필요는
          없어요. 기획이 시작되면 AI 질문에 하나씩 답하면 됩니다.
        </p>
      </li>

      <li class="guide__step">
        <span class="hp-fw--bold">3. 기획을 확인하고 다음 단계 선택하기</span>
        <p class="x-fc--secondary hp-fs--sm">
          기획만 남기려면 <strong>기획만 저장</strong>을 선택하세요.
          <strong>이대로 만들기</strong>를 선택하면 프로젝트가 만들어지고 앱 만들기에 나타나요. 회사
          메일로 온 GitLab 초대를 수락하면 앱 개발을 이어 갈 수 있어요.
        </p>
      </li>
    </ol>

    <p v-if="copyError" role="alert" class="x-fc--error hp-fs--sm">{{ copyError }}</p>
    <span role="status" class="sr-only">{{ copied ? '클립보드에 복사했어요.' : '' }}</span>
    <template #action>
      <x-button shape="solid" color="primary" text="확인했어요" @click="open = false" />
    </template>
  </x-modal>
</template>

<style scoped>
.guide__group,
.guide__step {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
}
.guide__steps {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-xl);
}
.guide__step-head,
.guide__box-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--x-spacing-sm);
}
.guide__details {
  padding: var(--x-spacing-lg);
  border: var(--x-border-width-md) solid var(--x-color-border-base);
  border-radius: var(--x-radius-lg);
}
.guide__details summary {
  cursor: pointer;
}
.guide__details-body {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-lg);
  margin-top: var(--x-spacing-lg);
}
.guide__icon-title {
  display: flex;
  align-items: center;
  gap: var(--x-spacing-xs);
}
.guide__box {
  display: flex;
  flex-direction: column;
  gap: var(--x-spacing-sm);
  padding: var(--x-spacing-md);
  border-radius: var(--x-radius-lg);
  background: var(--x-color-bg-secondary);
}
.guide__box--row {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}
.guide__code {
  overflow-wrap: anywhere;
  white-space: pre-wrap;
  user-select: text;
}
.guide__prompt {
  user-select: text;
}
</style>
