import { createHash } from 'node:crypto'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import { build, createServer } from 'vite'
import vue from '@vitejs/plugin-vue'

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
let gatewayNotFound
try {
  const renderer = await server.ssrLoadModule('/src/errors/render.ts')
  pages = await renderer.renderErrorPages()
  gatewayNotFound = await renderer.renderGatewayNotFoundPage()
} finally {
  await server.close()
}

const result = await build({
  ...common,
  plugins: [vue()],
  build: {
    write: false,
    assetsInlineLimit: 0,
    cssCodeSplit: true,
    minify: true,
    // 토큰·폰트(server.css)와 화면이 쓰는 x- 컴포넌트 스타일을 함께 빌드합니다.
    rolldownOptions: { input: path.join(frontend, 'src/errors/server-styles.ts') },
  },
})
if (Array.isArray(result) || !('output' in result))
  throw new Error('CSS 빌드 결과를 확인할 수 없습니다.')
const assets = result.output.filter((asset) => asset.type === 'asset')
const baseCss = assets
  .filter((asset) => asset.fileName.endsWith('.css'))
  .map((asset) => asset.source.toString())
  .join('\n')
if (!baseCss) throw new Error('에러 페이지 스타일이 생성되지 않았습니다.')
const license = await readFile(new URL('./licenses/Pretendard.txt', import.meta.url), 'utf8')

// 표시하는 글자를 포함하는 npm Pretendard 서브셋만 넣습니다. 오류 응답은 별도 폰트 요청을 하지 않습니다.
function embedFonts(text) {
  let css = baseCss
  const codepoints = new Set([...text].map((char) => char.codePointAt(0)))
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
  return '/* npm Pretendard — ' + license.replaceAll('*/', '* /') + ' */\n' + css.trimEnd() + '\n'
}
const css = embedFonts(pages.map((page) => page.body).join(''))
// 앱과 같은 파비콘(public/favicon.svg, 원본은 docs/assets/brand)을 data: 주소로 넣습니다. CSP는 img-src data:만 더 허용합니다.
const favicon =
  'data:image/svg+xml;base64,' +
  (await readFile(new URL('../public/favicon.svg', import.meta.url))).toString('base64')
const html = (page, script = '') =>
  '<!doctype html>\n<html lang="ko" data-color-theme="jade-green"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><meta name="robots" content="noindex,nofollow"><link rel="icon" href="' +
  favicon +
  '" type="image/svg+xml"><title>' +
  page.status +
  ' · ' +
  page.title +
  ' | GSCode</title><style>__GSCODE_ERROR_CSS__</style></head><body>' +
  page.body +
  (script && '<script>' + script + '</script>') +
  '</body></html>\n'

const outputs = new Map([[path.join(destination, 'error.css'), css]])
for (const page of pages) outputs.set(path.join(destination, page.status + '.html'), html(page))
// Envoy는 5xx 인증 응답을 오류로 처리하므로 프록시 자체가 같은 503 화면을 응답합니다.
// responseOverride의 body는 포맷 문자열입니다. CSS 등의 %를 %%로 이스케이프합니다.
outputs.set(
  path.resolve(frontend, '../../infra/helm/app-access/files/503.html'),
  html(pages.find((page) => page.status === 503))
    .replace('__GSCODE_ERROR_CSS__', css)
    .replaceAll('%', '%%'),
)

// Gateway에 맞는 경로가 없는 앱 주소의 404 화면은 정적 게이트웨이(Nginx)가 파일 그대로 응답합니다.
// 플랫폼 홈 주소(__GSCODE_HOME_URL__)는 Nginx가 응답할 때 환경별 값으로 바꿉니다. 화면에 쓰인 글자의 폰트만 넣습니다.
// 뒤로 가기만 스크립트가 필요하므로 CSP는 이 스크립트의 해시만 허용합니다(default.conf.template).
const staticGateway = path.resolve(frontend, '../../infra/k8s/platform/static-gateway')
const backScript =
  "document.querySelector('[data-gscode-back]').addEventListener('click',function(event){if(history.length>1){event.preventDefault();history.back()}})"
outputs.set(
  path.join(staticGateway, 'not-found.html'),
  html(gatewayNotFound, backScript).replace(
    '__GSCODE_ERROR_CSS__',
    embedFonts(gatewayNotFound.body),
  ),
)
const nginxConfig = path.join(staticGateway, 'default.conf.template')
const scriptSource =
  "script-src 'sha256-" + createHash('sha256').update(backScript).digest('base64') + "'"
const currentConfig = await readFile(nginxConfig, 'utf8')
if (!/script-src 'sha256-[A-Za-z0-9+/=]+'/.test(currentConfig))
  throw new Error('정적 게이트웨이 설정에 404 화면의 script-src 해시가 없습니다: ' + nginxConfig)
outputs.set(nginxConfig, currentConfig.replace(/script-src 'sha256-[A-Za-z0-9+/=]+'/, scriptSource))

for (const [target, contents] of outputs) {
  if (check) {
    const existing = await readFile(target, 'utf8').catch(() => '')
    if (existing !== contents)
      throw new Error(
        '에러 페이지가 최신 상태가 아닙니다. npm run build:error-pages: ' +
          path.relative(path.resolve(frontend, '../..'), target),
      )
  } else {
    await mkdir(path.dirname(target), { recursive: true })
    await writeFile(target, contents, 'utf8')
  }
}
console.log(
  (check ? '검증' : '생성') +
    ' 완료: 공통 에러 페이지 ' +
    pages.length +
    '종과 Gateway 404 화면, 스타일·폰트 ' +
    Math.round(Buffer.byteLength(css) / 1024) +
    ' KiB',
)
