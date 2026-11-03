import { mkdir, realpath } from 'node:fs/promises';
import { isAbsolute, relative, resolve, sep } from 'node:path';
import { createInterface } from 'node:readline';
import { PGlite } from '@electric-sql/pglite';
import { PGLiteSocketServer } from '@electric-sql/pglite-socket';

// 검증 도구는 자기 build 아래의 데이터만 열고 종료 시에도 삭제하지 않는다.
const root = resolve('build/probe-data');
await mkdir(root, { recursive: true });
const dataDir = resolve(process.argv[2] ?? '');
const subpath = relative(root, dataDir);
if (!subpath || subpath.startsWith(`..${sep}`) || subpath === '..' || isAbsolute(subpath)) {
  throw new Error('Data directory must be inside build/probe-data');
}
await mkdir(dataDir, { recursive: true });
const realRoot = await realpath(root);
const realData = await realpath(dataDir);
const realSubpath = relative(realRoot, realData);
if (!realSubpath || realSubpath === '..' || realSubpath.startsWith(`..${sep}`) || isAbsolute(realSubpath)) {
  throw new Error('Data directory resolves outside build/probe-data');
}
const maxConnections = Number(process.argv[3] ?? '1');
if (![1, 2].includes(maxConnections)) throw new Error('Only probe connection limits 1 or 2 are allowed');

const db = new PGlite(realData);
await db.waitReady;
const server = new PGLiteSocketServer({ db, host: '127.0.0.1', port: 0, maxConnections });
await server.start();
console.log(`READY ${server.getServerConn()}`);

const input = createInterface({ input: process.stdin });
let stopping = false;
async function shutdown() {
  if (stopping) return;
  stopping = true;
  input.close();
  await server.stop();
  await db.close();
  console.log('CLOSED');
  process.stdin.destroy();
}
input.on('line', (line) => {
  if (line === 'stop') shutdown().catch((error) => { console.error(error); process.exitCode = 1; });
});
input.on('close', () => { shutdown().catch((error) => { console.error(error); process.exitCode = 1; }); });
process.on('SIGINT', () => { shutdown().catch((error) => { console.error(error); process.exitCode = 1; }); });
