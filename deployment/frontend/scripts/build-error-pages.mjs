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
    // 토큰(server.css)과 화면이 쓰는 x- 컴포넌트 스타일을 함께 빌드합니다. 글꼴(@font-face)은 결과에서 뺍니다.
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
// 오류 화면에는 글꼴 파일을 넣지 않습니다(S15P31A406-597). 글꼴 4종을 base64로 넣으면 응답 1건이 약 400KB가 되어,
// 로그인 전(익명) 요청마다 인증 서버 CPU와 전송량이 크게 늘었습니다. 글꼴은 토큰의 --x-font-family 순서대로
// 기기에 설치된 Pretendard, 없으면 시스템 한글 글꼴(Apple SD Gothic Neo, 맑은 고딕 등)로 보입니다.
// 별도 글꼴 파일로 나누지 않는 이유: 오류 화면은 인증 서버·Envoy 503·정적 게이트웨이 404가 외부 파일 없이 그대로
// 응답해야 하고, 앱 주소에서 인증 없이 열리는 글꼴 경로를 따로 둬야 하기 때문입니다.
function withoutFonts() {
  const css = baseCss.replace(/@font-face\s*\{[^}]*\}/g, '')
  if (/@font-face|url\((?!['"]?data:)/i.test(css))
    throw new Error('오류 응답에 글꼴 또는 외부 파일 의존성이 남아 있습니다.')
  return css.trimEnd() + '\n'
}
const css = withoutFonts()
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
// 플랫폼 홈 주소(__GSCODE_HOME_URL__)는 Nginx가 응답할 때 환경별 값으로 바꿉니다. 글꼴은 넣지 않습니다.
// 뒤로 가기만 스크립트가 필요하므로 CSP는 이 스크립트의 해시만 허용합니다(default.conf.template).
const staticGateway = path.resolve(frontend, '../../infra/k8s/platform/static-gateway')
const backScript =
  "document.querySelector('[data-gscode-back]').addEventListener('click',function(event){if(history.length>1){event.preventDefault();history.back()}})"
outputs.set(
  path.join(staticGateway, 'not-found.html'),
  html(gatewayNotFound, backScript).replace('__GSCODE_ERROR_CSS__', css),
)
const nginxConfig = path.join(staticGateway, 'default.conf.template')
const scriptSource =
  "script-src 'sha256-" + createHash('sha256').update(backScript).digest('base64') + "'"
const currentConfig = await readFile(nginxConfig, 'utf8')
if (!/script-src 'sha256-[A-Za-z0-9+/=]+'/.test(currentConfig))
  throw new Error('정적 게이트웨이 설정에 404 화면의 script-src 해시가 없습니다: ' + nginxConfig)
outputs.set(nginxConfig, currentConfig.replace(/script-src 'sha256-[A-Za-z0-9+/=]+'/, scriptSource))

// 로그인 전(익명) 요청에도 그대로 보내는 화면이므로 크기를 묶어 둡니다. 인증 서버 화면은 HTML과 error.css를 합친 크기입니다.
const maxPageBytes = 64 * 1024
const pageSizes = [
  ...pages.map((page) => [page.status + '.html', html(page).replace('__GSCODE_ERROR_CSS__', css)]),
  ...[...outputs].filter(([target]) => target.endsWith('.html')),
].map(([name, contents]) => [path.basename(name), Buffer.byteLength(contents)])
for (const [name, bytes] of pageSizes)
  if (bytes > maxPageBytes)
    throw new Error(`오류 화면 ${name}이 ${bytes}바이트입니다. 상한은 ${maxPageBytes}바이트입니다.`)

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
    '종과 Gateway 404 화면, 스타일 ' +
    Math.round(Buffer.byteLength(css) / 1024) +
    ' KiB',
)
