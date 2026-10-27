import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import { copyFile } from 'node:fs/promises'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const repo = path.resolve(frontend, '../..')
const outDir = path.resolve(
  repo,
  'development-guardrail/plugins/gscode/skills/gscode-plan/assets/selection-ui',
)
if (!outDir.startsWith(repo + path.sep)) throw new Error('Output must stay in repository')
await build({
  configFile: false,
  logLevel: 'warn',
  root: path.join(frontend, 'src/planning-selector'),
  base: './',
  cacheDir: path.join(frontend, 'node_modules/.vite-planning-selector'),
  plugins: [vue(), tailwindcss()],
  resolve: { alias: { '@': path.join(frontend, 'src') } },
  build: { outDir, emptyOutDir: true, sourcemap: false, assetsInlineLimit: 0 },
})
await copyFile(
  path.join(frontend, 'scripts/licenses/Pretendard.txt'),
  path.join(outDir, 'Pretendard.txt'),
)
console.log('GSCode 선택 화면 생성 완료')
