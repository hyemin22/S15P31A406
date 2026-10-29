// x- 컴포넌트 원본(deployment/frontend/src/components/x)을 운영 관리와 두 표준 템플릿에 복사합니다.
// 각 프론트엔드는 Docker 빌드 범위가 자기 폴더라서 공유 패키지 대신 같은 복사본을 둡니다(ADR 0038).
//   node scripts/sync-x-components.mjs          복사본을 원본과 같게 맞춥니다.
//   node scripts/sync-x-components.mjs --check  다른 파일이 있으면 목록을 보이고 1로 끝납니다(CI·테스트).
import { cpSync, existsSync, readdirSync, readFileSync, rmSync, statSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const repoRoot = fileURLToPath(new URL('../../../', import.meta.url))
const source = path.join(repoRoot, 'deployment/frontend/src/components/x')
export const X_COMPONENT_TARGETS = [
  'ops/frontend/src/components/x',
  'development-guardrail/templates/frontend/frontend/src/components/x',
  'development-guardrail/templates/fullstack/frontend/src/components/x',
]

function listFiles(dir, base = dir) {
  if (!existsSync(dir)) return []
  return readdirSync(dir).flatMap((name) => {
    const full = path.join(dir, name)
    return statSync(full).isDirectory()
      ? listFiles(full, base)
      : [path.relative(base, full).replaceAll('\\', '/')]
  })
}

// 줄바꿈(CRLF·LF) 차이는 Git 설정 따라 달라지므로 비교에서 뺍니다.
function sameContent(a, b) {
  return readFileSync(a, 'utf8').replaceAll('\r\n', '\n') === readFileSync(b, 'utf8').replaceAll('\r\n', '\n')
}

export function diffTarget(target) {
  const targetDir = path.join(repoRoot, target)
  const expected = listFiles(source)
  const actual = new Set(listFiles(targetDir))
  const problems = []
  for (const file of expected) {
    if (!actual.has(file)) problems.push(`없음: ${target}/${file}`)
    else if (!sameContent(path.join(source, file), path.join(targetDir, file)))
      problems.push(`다름: ${target}/${file}`)
    actual.delete(file)
  }
  for (const file of actual) problems.push(`원본에 없음: ${target}/${file}`)
  return problems
}

function main() {
  const check = process.argv.includes('--check')
  if (check) {
    const problems = X_COMPONENT_TARGETS.flatMap(diffTarget)
    if (problems.length) {
      console.error('x- 컴포넌트 복사본이 원본과 다릅니다. deployment/frontend에서 npm run sync:x를 실행하세요.')
      for (const problem of problems) console.error(`  ${problem}`)
      process.exit(1)
    }
    console.log('x- 컴포넌트 복사본이 원본과 같습니다.')
    return
  }
  for (const target of X_COMPONENT_TARGETS) {
    const targetDir = path.join(repoRoot, target)
    rmSync(targetDir, { recursive: true, force: true })
    cpSync(source, targetDir, { recursive: true })
    console.log(`복사함: ${target}`)
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === path.resolve(process.argv[1])) main()
