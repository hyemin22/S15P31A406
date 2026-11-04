import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 배포 플랫폼의 거버넌스 RAG 설정(ADR 0044·0048). rag.enabled로 켜고, 판정 LLM key는 Secret deployment-env로 따로 넣습니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const base = ['--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid',
  '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification'])]
const render = (...options) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode', ...base, ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')
const deployment = (yaml, name) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: Deployment\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))
const env = (part, key) => part.match(new RegExp('- \\{name: ' + key + ', value: "([^"]*)"\\}'))?.[1]
const memoryLimit = (part) => part.match(/limits:\n\s+memory: (\S+)/)?.[1]
const memoryRequest = (part) => part.match(/requests:\n\s+cpu: \S+\n\s+memory: (\S+)/)?.[1]
const enabled = ['--set', 'rag.enabled=true']
const disabled = ['--set', 'rag.enabled=false']

test('운영 기본값은 RAG를 켜고, 판정 LLM은 Ollama 클라우드 gemma4:31b다', () => {
  const part = deployment(render(), 'deployment-backend')
  assert.equal(env(part, 'RAG_ENABLED'), 'true')
  assert.equal(env(part, 'RAG_LLM_BASE_URL'), 'https://ollama.com/v1')
  assert.equal(env(part, 'RAG_LLM_MODEL'), 'gemma4:31b')
  assert.equal(memoryRequest(part), '1200Mi')
})

test('끄면 판정 LLM 설정과 RAG 메모리를 넣지 않는다', () => {
  const part = deployment(render(...disabled), 'deployment-backend')
  assert.equal(env(part, 'RAG_ENABLED'), 'false')
  for (const key of ['RAG_LLM_BASE_URL', 'RAG_LLM_MODEL', 'RAG_LLM_API_KEY', 'RAG_MODEL_DIR']) {
    assert.doesNotMatch(part, new RegExp('name: ' + key + '\\b'))
  }
  assert.equal(env(part, 'JAVA_TOOL_OPTIONS'), '-XX:MaxRAMPercentage=75')
  assert.equal(memoryLimit(part), '1Gi')
  assert.equal(memoryRequest(part), '640Mi')
})

test('켜면 판정 LLM 주소·모델 이름을 넣고, 힙을 고정한 채 모델이 쓰는 메모리만큼 늘린다', () => {
  const part = deployment(render(...enabled, '--set-string', 'rag.llm.model=gemma4:31b'), 'deployment-backend')
  assert.equal(env(part, 'RAG_ENABLED'), 'true')
  assert.equal(env(part, 'RAG_LLM_BASE_URL'), 'https://ollama.com/v1')
  assert.equal(env(part, 'RAG_LLM_MODEL'), 'gemma4:31b')
  // key는 비밀값이라 Deployment에 값으로 넣지 않습니다(Secret deployment-env, secrets.deployment.ragLlmApiKey).
  assert.doesNotMatch(part, /name: RAG_LLM_API_KEY\b/)
  assert.equal(env(part, 'JAVA_TOOL_OPTIONS'), '-Xmx768m')
  assert.equal(memoryLimit(part), '1600Mi')
  assert.equal(memoryRequest(part), '1200Mi')
})

test('켜도 다른 백엔드의 힙·메모리와 환경 변수는 그대로다', () => {
  const yaml = render(...enabled, '--set-string', 'rag.llm.model=gemma4:31b')
  for (const name of ['auth', 'ops-backend']) {
    const part = deployment(yaml, name)
    assert.equal(env(part, 'JAVA_TOOL_OPTIONS'), '-XX:MaxRAMPercentage=75', name)
    assert.equal(memoryLimit(part), '1Gi', name)
    assert.doesNotMatch(part, /name: RAG_/, name)
  }
})

test('모델 이름을 비운 채 켜면 모델을 넣지 않고, 주소는 바꿀 수 있다', () => {
  const part = deployment(render(...enabled, '--set-string', 'rag.llm.model=', '--set-string', 'rag.llm.baseUrl=http://ollama.gscode:11434/v1'), 'deployment-backend')
  assert.equal(env(part, 'RAG_ENABLED'), 'true')
  assert.equal(env(part, 'RAG_LLM_BASE_URL'), 'http://ollama.gscode:11434/v1')
  assert.doesNotMatch(part, /name: RAG_LLM_MODEL\b/)
})

test('켠 채 주소나 힙을 비우면 렌더링을 멈춘다', () => {
  assert.throws(() => render(...enabled, '--set-string', 'rag.llm.baseUrl='), /rag\.llm\.baseUrl이 필요합니다/)
  assert.throws(() => render(...enabled, '--set-string', 'rag.heap='), /rag\.heap이 필요합니다/)
})
