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

// 판정 LLM 주소·모델을 SSM 대신 차트 값으로 넣습니다(S15P31A406-572 전 방식).
const fromChart = ['--set', 'secrets.deployment.ragLlmBaseUrl=false', '--set', 'secrets.deployment.ragLlmModel=false']
const secretData = (yaml) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: ExternalSecret\n') &&
  part.includes('\nmetadata:\n  name: deployment-env\n'))
const secretKeys = (yaml) => [...secretData(yaml).matchAll(/- secretKey: (\S+)/g)].map((m) => m[1])

test('운영 기본값은 RAG를 켜고, 판정 LLM 주소·모델·key를 모두 SSM(deployment-env)에서 읽는다', () => {
  const yaml = render()
  const part = deployment(yaml, 'deployment-backend')
  assert.equal(env(part, 'RAG_ENABLED'), 'true')
  // Deployment env가 envFrom보다 앞서므로, SSM에서 읽는 값은 env에 넣지 않아야 합니다.
  for (const key of ['RAG_LLM_BASE_URL', 'RAG_LLM_MODEL', 'RAG_LLM_API_KEY']) {
    assert.doesNotMatch(part, new RegExp('name: ' + key + '\\b'), key)
    assert.ok(secretKeys(yaml).includes(key), key)
  }
  assert.match(secretData(yaml), /- secretKey: RAG_LLM_BASE_URL\n\s+remoteRef:\n\s+key: \/gscode\/prod\/deployment\/rag-llm-base-url/)
  assert.match(secretData(yaml), /- secretKey: RAG_LLM_MODEL\n\s+remoteRef:\n\s+key: \/gscode\/prod\/deployment\/rag-llm-model/)
  assert.equal(memoryRequest(part), '1200Mi')
})

test('주소와 모델은 하나씩 SSM으로 옮길 수 있다', () => {
  const urlOnly = deployment(render('--set', 'secrets.deployment.ragLlmModel=false'), 'deployment-backend')
  assert.doesNotMatch(urlOnly, /name: RAG_LLM_BASE_URL\b/)
  assert.equal(env(urlOnly, 'RAG_LLM_MODEL'), 'gemma4:31b')
  const modelOnly = deployment(render('--set', 'secrets.deployment.ragLlmBaseUrl=false'), 'deployment-backend')
  assert.equal(env(modelOnly, 'RAG_LLM_BASE_URL'), 'https://ollama.com/v1')
  assert.doesNotMatch(modelOnly, /name: RAG_LLM_MODEL\b/)
})

test('SSM에서 읽으면 차트의 주소를 비워도 렌더링한다', () => {
  const part = deployment(render('--set-string', 'rag.llm.baseUrl='), 'deployment-backend')
  assert.doesNotMatch(part, /name: RAG_LLM_BASE_URL\b/)
})

test('SSM을 끄면 판정 LLM은 차트 값(Ollama 클라우드 gemma4:31b)이다', () => {
  const yaml = render(...fromChart)
  const part = deployment(yaml, 'deployment-backend')
  assert.equal(env(part, 'RAG_LLM_BASE_URL'), 'https://ollama.com/v1')
  assert.equal(env(part, 'RAG_LLM_MODEL'), 'gemma4:31b')
  assert.deepEqual(secretKeys(yaml).filter((key) => key.startsWith('RAG_')), ['RAG_LLM_API_KEY'])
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
  const part = deployment(render(...enabled, ...fromChart, '--set-string', 'rag.llm.model=gemma4:31b'), 'deployment-backend')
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
  const part = deployment(render(...enabled, ...fromChart, '--set-string', 'rag.llm.model=', '--set-string', 'rag.llm.baseUrl=http://ollama.gscode:11434/v1'), 'deployment-backend')
  assert.equal(env(part, 'RAG_ENABLED'), 'true')
  assert.equal(env(part, 'RAG_LLM_BASE_URL'), 'http://ollama.gscode:11434/v1')
  assert.doesNotMatch(part, /name: RAG_LLM_MODEL\b/)
})

test('차트 값을 쓰면서 주소를 비우거나, 켠 채 힙을 비우면 렌더링을 멈춘다', () => {
  assert.throws(() => render(...enabled, ...fromChart, '--set-string', 'rag.llm.baseUrl='), /rag\.llm\.baseUrl이 필요합니다/)
  assert.throws(() => render(...enabled, '--set-string', 'rag.heap='), /rag\.heap이 필요합니다/)
})
