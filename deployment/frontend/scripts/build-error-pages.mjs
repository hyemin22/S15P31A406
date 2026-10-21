import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import { build, createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const destination = path.resolve(frontend, '../../auth/src/main/resources/app-errors')
const check = process.argv.includes('--check')
const common = {
  configFile: false,
  root: frontend,
  // 화면 생성용 임시 Vite 서버가 실행 중인 프론트 개발 캐시를 변경하지 않습니다.
  cacheDir: path.join(frontend, 'node_modules/.vite-error-pages'),
  logLevel: 'error',
  resolve: { alias: { '@': path.join(frontend, 'src') } },
}
const server = await createServer({
  ...common,
  plugins: [vue()],
  server: { middlewareMode: true, hmr: false, watch: null },
  appType: 'custom',
})
let pages
try {
  const renderer = await server.ssrLoadModule('/src/errors/render.ts')
  pages = await renderer.renderErrorPages()
} finally {
  await server.close()
}

const result = await build({
  ...common,
  plugins: [tailwindcss()],
  build: {
    write: false,
    assetsInlineLimit: 0,
    cssCodeSplit: true,
    minify: true,
    rolldownOptions: { input: path.join(frontend, 'src/errors/server.css') },
  },
})
if (Array.isArray(result) || !('output' in result))
  throw new Error('CSS 빌드 결과를 확인할 수 없습니다.')
const assets = result.output.filter((asset) => asset.type === 'asset')
let css = assets
  .filter((asset) => asset.fileName.endsWith('.css'))
  .map((asset) => asset.source.toString())
  .join('\n')
if (!css) throw new Error('에러 페이지 스타일이 생성되지 않았습니다.')

// 표시하는 글자를 포함하는 npm Pretendard 서브셋만 넣습니다. 오류 응답은 별도 폰트 요청을 하지 않습니다.
const codepoints = new Set(
  [...pages.map((page) => page.body).join('')].map((char) => char.codePointAt(0)),
)
for (const match of css.matchAll(/@font-face\s*\{[^}]*\}/g)) {
  const face = match[0]
  const unicode = face.match(/unicode-range:\s*([^;}]+)/i)?.[1]
  const needed =
    !unicode ||
    unicode.split(',').some((item) => {
      const [from, to = from] = item.trim().replace(/^u\+/i, '').split('-')
      const start = Number.parseInt(from.replaceAll('?', '0'), 16)
      const end = Number.parseInt(to.replaceAll('?', 'f'), 16)
      return [...codepoints].some((code) => code >= start && code <= end)
    })
  if (!needed) {
    css = css.replace(face, '')
    continue
  }
  let embedded = face
  for (const source of face.matchAll(/url\(([^)]+)\)/g)) {
    const name = source[1].replace(/^['"]|['"]$/g, '').replace(/^\//, '')
    const asset = assets.find(
      (entry) => entry.fileName === name || path.basename(entry.fileName) === path.basename(name),
    )
    if (!asset) throw new Error('폰트 파일이 생성되지 않았습니다: ' + name)
    embedded = embedded.replace(
      source[0],
      'url(data:font/woff2;base64,' + Buffer.from(asset.source).toString('base64') + ')',
    )
  }
  css = css.replace(face, embedded)
}
if (/url\((?!['"]?data:)/i.test(css))
  throw new Error('오류 응답에 외부 파일 의존성이 남아 있습니다.')
const license = await readFile(new URL('./licenses/Pretendard.txt', import.meta.url), 'utf8')
css = '/* npm Pretendard — ' + license.replaceAll('*/', '* /') + ' */\n' + css.trimEnd() + '\n'

const files = new Map([['error.css', css]])
for (const page of pages) {
  files.set(
    page.status + '.html',
    '<!doctype html>\n<html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><meta name="robots" content="noindex,nofollow"><title>' +
      page.status +
      ' · ' +
      page.title +
      ' | GSCode</title><style>__GSCODE_ERROR_CSS__</style></head><body>' +
      page.body +
      '</body></html>\n',
  )
}
await mkdir(destination, { recursive: true })
for (const [name, contents] of files) {
  const target = path.join(destination, name)
  if (check) {
    const existing = await readFile(target, 'utf8').catch(() => '')
    if (existing !== contents)
      throw new Error('에러 페이지가 최신 상태가 아닙니다. npm run build:error-pages: ' + name)
  } else {
    await writeFile(target, contents, 'utf8')
  }
}
// Envoy는 5xx 인증 응답을 오류로 처리하므로 프록시 자체가 같은 503 화면을 응답합니다.
// responseOverride의 body는 포맷 문자열입니다. CSS 등의 %를 %%로 이스케이프합니다.
const gatewayDestination = path.resolve(frontend, '../../infra/helm/app-access/files/503.html')
const gatewayPage = files.get('503.html').replace('__GSCODE_ERROR_CSS__', css).replaceAll('%', '%%')
if (check) {
  const existing = await readFile(gatewayDestination, 'utf8').catch(() => '')
  if (existing !== gatewayPage)
    throw new Error('Gateway 503 페이지가 최신 상태가 아닙니다. npm run build:error-pages')
} else {
  await mkdir(path.dirname(gatewayDestination), { recursive: true })
  await writeFile(gatewayDestination, gatewayPage, 'utf8')
}
console.log(
  (check ? '검증' : '생성') +
    ' 완료: 공통 에러 페이지 ' +
    pages.length +
    '종, 스타일·폰트 ' +
    Math.round(Buffer.byteLength(css) / 1024) +
    ' KiB',
)
