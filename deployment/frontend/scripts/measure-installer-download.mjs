// 실제 사용자 프로필·토큰·운영 서버를 사용하지 않는 Chrome 다운로드 측정 fixture.
// node scripts/measure-installer-download.mjs [--baseline-only]
import { spawn, execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { createServer } from 'node:http'
import { mkdtemp, readFile, mkdir, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import ts from 'typescript'

const root = path.resolve(import.meta.dirname, '..')
const fixture = await mkdtemp(path.join(tmpdir(), 'gscode-download-measure-'))
const baseline = execFileSync('git', ['show', 'c8b38ae4:deployment/frontend/src/api/plugin.ts'], {
  cwd: root,
  encoding: 'utf8',
})
const current = await readFile(path.join(root, 'src/api/plugin.ts'), 'utf8')
const bytes = Buffer.alloc(Math.round(6.3 * 1024 * 1024))
bytes.write('MZ')
bytes.writeUInt32LE(64, 60)
bytes.write('PE\0\0', 64)
const sha256 = createHash('sha256').update(bytes).digest('hex')
const transfers = []
let failTransfer = false
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const server = createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost')
  if (url.pathname === '/module.js') {
    const source = (url.searchParams.get('mode') === 'baseline' ? baseline : current).replace(
      /^import \{ authorizedFetch \} from '\.\/http'$/m,
      'const authorizedFetch = window.authorizedFetch',
    )
    res.setHeader('Content-Type', 'text/javascript')
    res.end(
      ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext } }).outputText,
    )
  } else if (url.pathname.endsWith('/download-tickets')) {
    await sleep(100)
    res.setHeader('Content-Type', 'application/json')
    res.end(
      JSON.stringify({
        data: {
          filename: 'GSCode-Setup-1.0.0.exe',
          sha256,
          expiresAt: new Date(Date.now() + 120_000).toISOString(),
          downloadUrl: '/api/v1/plugins/gscode/installer',
          ticket: 'a'.repeat(64) + '.' + 'b'.repeat(43),
        },
      }),
    )
  } else if (url.pathname.endsWith('/download') || url.pathname.endsWith('/installer')) {
    if (failTransfer) {
      res.writeHead(403, {
        'Content-Type': 'application/json',
        'X-Frame-Options': 'SAMEORIGIN',
        'Cache-Control': 'no-store',
      })
      res.end(JSON.stringify({ error: { code: 'ERR-PLUGIN-03' } }))
      return
    }
    if (url.pathname.endsWith('/download')) await sleep(100)
    const timing = { firstByte: performance.now(), lastByte: 0 }
    transfers.push(timing)
    res.writeHead(200, {
      'Content-Type': 'application/vnd.microsoft.portable-executable',
      'Content-Disposition': 'attachment; filename="GSCode-Setup-1.0.0.exe"',
      'Content-Length': bytes.length,
      'X-Content-SHA256': sha256,
    })
    for (let offset = 0; offset < bytes.length && !res.destroyed; offset += 65536) {
      res.write(bytes.subarray(offset, offset + 65536))
      timing.lastByte = performance.now()
      await sleep(10)
    }
    res.end()
  } else {
    res.setHeader('Content-Type', 'text/html')
    res.end(`<script>
      window.authorizedFetch = async (url, init = {}, observe) => {
        const start = performance.now(); await new Promise(r => setTimeout(r, 120));
        const authenticationMs = performance.now() - start;
        const response = await fetch(url, {...init, headers: {Authorization: 'Bearer fixture-only'}});
        observe?.onTiming?.({authenticationMs, responseHeadersMs: performance.now() - start - authenticationMs});
        window.authenticationMs = authenticationMs; return response;
      };
      window.run = async mode => {
        const module = await import('/module.js?mode=' + mode);
        window.transferError = '';
        const start = performance.now(); await module.downloadInstaller(message => window.transferError = message);
        return {handoffMs: performance.now() - start, authenticationMs: window.authenticationMs};
      };
    </script>`)
  }
})
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
const address = `http://127.0.0.1:${server.address().port}`
const chrome = process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const child = spawn(
  chrome,
  [
    '--headless=new',
    '--no-first-run',
    '--disable-background-networking',
    '--remote-debugging-port=0',
    `--user-data-dir=${path.join(fixture, 'profile')}`,
    'about:blank',
  ],
  { windowsHide: true, stdio: 'ignore' },
)
let socket
let nextId = 0
const pending = new Map()
const subscribers = new Set()
function call(method, params = {}, sessionId) {
  const id = ++nextId
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => {
      pending.delete(id)
      reject(new Error(`CDP timeout: ${method}`))
    }, 30000)
    pending.set(id, {
      resolve: (value) => {
        clearTimeout(timeout)
        resolve(value)
      },
      reject,
    })
    socket.send(JSON.stringify({ id, method, params, ...(sessionId ? { sessionId } : {}) }))
  })
}
try {
  let active
  for (let attempt = 0; attempt < 100; attempt++) {
    try {
      active = (await readFile(path.join(fixture, 'profile/DevToolsActivePort'), 'utf8'))
        .trim()
        .split('\n')
      break
    } catch {
      await sleep(100)
    }
  }
  if (!active) throw new Error('Chrome fixture did not start')
  socket = new WebSocket(`ws://127.0.0.1:${active[0]}${active[1]}`)
  await new Promise((resolve, reject) => {
    socket.onopen = resolve
    socket.onerror = reject
  })
  socket.onmessage = ({ data }) => {
    const message = JSON.parse(data)
    if (message.id && pending.has(message.id)) {
      const callback = pending.get(message.id)
      pending.delete(message.id)
      if (message.error) callback.reject(new Error(message.error.message))
      else callback.resolve(message.result)
    }
    for (const subscriber of subscribers) subscriber(message)
  }
  await call('Browser.setDownloadBehavior', {
    behavior: 'allow',
    downloadPath: path.join(fixture, 'downloads'),
    eventsEnabled: true,
  })
  const { targetId } = await call('Target.createTarget', { url: 'about:blank' })
  const { sessionId } = await call('Target.attachToTarget', { targetId, flatten: true })
  await call('Page.enable', {}, sessionId)
  const results = []
  for (const mode of process.argv.includes('--baseline-only')
    ? ['baseline']
    : ['baseline', 'current']) {
    await call('Page.navigate', { url: address }, sessionId)
    for (let attempt = 0; attempt < 100; attempt++) {
      const ready = await call('Runtime.evaluate', { expression: 'typeof window.run' }, sessionId)
      if (ready.result.value === 'function') break
      await sleep(20)
    }
    const started = performance.now()
    let began = 0
    const completed = new Promise((resolve, reject) => {
      const timeout = setTimeout(() => reject(new Error('Download fixture timed out')), 15000)
      const listener = (message) => {
        if (message.method === 'Browser.downloadWillBegin') began = performance.now()
        if (message.method === 'Browser.downloadProgress' && message.params.state === 'completed') {
          clearTimeout(timeout)
          subscribers.delete(listener)
          resolve()
        }
      }
      subscribers.add(listener)
    })
    const evaluated = await call(
      'Runtime.evaluate',
      { expression: `window.run('${mode}')`, awaitPromise: true, returnByValue: true },
      sessionId,
    )
    if (evaluated.exceptionDetails) throw new Error(JSON.stringify(evaluated.exceptionDetails))
    await completed
    const transfer = transfers.at(-1)
    results.push({
      mode,
      ...evaluated.result.value,
      downloadListMs: Math.round(began - started),
      lastServerByteMs: Math.round(transfer.lastByte - started),
      listedBeforeTransferEnd: began < transfer.lastByte,
    })
  }
  let transferErrorShown = false
  let errorCreatedDownload = false
  if (!process.argv.includes('--baseline-only')) {
    failTransfer = true
    const listener = (message) => {
      if (message.method === 'Browser.downloadWillBegin') errorCreatedDownload = true
    }
    subscribers.add(listener)
    await call(
      'Runtime.evaluate',
      { expression: "window.run('error')", awaitPromise: true },
      sessionId,
    )
    for (let attempt = 0; attempt < 50; attempt++) {
      const value = await call(
        'Runtime.evaluate',
        { expression: 'Boolean(window.transferError)', returnByValue: true },
        sessionId,
      )
      if (value.result.value) {
        transferErrorShown = true
        break
      }
      await sleep(100)
    }
    subscribers.delete(listener)
    if (!transferErrorShown || errorCreatedDownload)
      throw new Error('JSON download error was not safely shown')
  }
  const output = {
    environment:
      'isolated Chrome fixture; 120ms auth, 100ms server delay, 6.3MiB in 64KiB/10ms chunks; not production timings',
    results,
    transferErrorShown,
    errorCreatedDownload,
  }
  await mkdir(path.join(root, 'build'), { recursive: true })
  await writeFile(
    path.join(root, 'build/download-measurements.json'),
    JSON.stringify(output, null, 2),
  )
  console.log(JSON.stringify(output, null, 2))
} finally {
  if (socket?.readyState === WebSocket.OPEN) {
    try {
      await call('Browser.close')
    } catch {}
    socket.close()
  }
  child.kill()
  server.closeAllConnections()
  server.close()
}
