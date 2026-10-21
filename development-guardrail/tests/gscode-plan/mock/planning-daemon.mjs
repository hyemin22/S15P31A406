// Detached local planning web server. Started by ensureDaemon() in mock/planning-control.mjs so the browser UI outlives the
// MCP stdio process; sessions live in the shared file store, not in memory. One daemon per state directory:
//   server.lock  exclusive-create lock held for the daemon's lifetime ({pid, instance_id})
//   server.json  {pid, port, url, instance_id, admin_token} for reuse (GET /healthz) and stop (POST /admin/shutdown)
// Exits by itself once no session is pending and nothing has used it for GSCODE_PLANNING_IDLE_MS.
import crypto from 'node:crypto';
import fs from 'node:fs';
import { createStore, defaultStateDir, ensurePrivateDir, envMs, readJson, unlinkQuiet, writeJsonAtomic } from './planning-store.mjs';
import { createPlanningServer, SERVICE } from './planning-local-server.mjs';
import { checkHealth, isPidAlive, removeIfOwned, statePaths } from './planning-control.mjs';
import { createDiag } from './diag.mjs';

const env=process.env;
const STARTUP_GRACE_MS=10000;
const diag=createDiag((env.GSCODE_DIAG_SOURCE||'host')+':daemon');
diag.setClient('planning-daemon');
const dir=ensurePrivateDir(defaultStateDir(env));
const {info:INFO,lock:LOCK}=statePaths(dir);
const idleMs=envMs(env.GSCODE_PLANNING_IDLE_MS,10*60*1000);
const instanceId=crypto.randomBytes(16).toString('hex');
const adminToken=crypto.randomBytes(32).toString('base64url');

// true: this process owns the lock. false: a healthy or still-starting daemon already owns this state directory.
async function acquireLock(){
 for(let attempt=0;attempt<2;attempt++){
  try{
   const fd=fs.openSync(LOCK,'wx',0o600);
   try{fs.writeFileSync(fd,JSON.stringify({pid:process.pid,instance_id:instanceId,created_at:Date.now()}));}finally{fs.closeSync(fd);}
   return true;
  }catch(e){if(e.code!=='EEXIST')throw e;}
  if(await checkHealth(readJson(INFO)))return false;
  const lock=readJson(LOCK);
  let age=Infinity;try{age=Date.now()-fs.statSync(LOCK).mtimeMs;}catch{}
  if(age<STARTUP_GRACE_MS&&(!lock||isPidAlive(lock.pid)))return false;
  // Stale lock: its owner is gone or never became healthy. Remove only that exact lock (no process is signalled) and retry.
  if(lock)removeIfOwned(LOCK,lock.instance_id);else unlinkQuiet(LOCK);
 }
 return false;
}

if(!await acquireLock()){
 diag('daemon not started',{reason:'another planning server owns this state directory'});
 process.exit(0);
}

const store=createStore({dir,log:diag});
let lastActivity=Date.now(),stopping=false,tick=null;
const server=createPlanningServer({
 store,instanceId,adminTokenHash:crypto.createHash('sha256').update(adminToken).digest(),
 port:Number(env.GSCODE_PLANNING_PORT)||0,log:diag,
 onActivity:()=>{lastActivity=Date.now();},
 onShutdownRequest:()=>stop('admin shutdown'),
});

// Synchronous up to server.close(): a request that races the decision either counts as activity first or is refused,
// in which case the caller starts a fresh daemon that finds the session files on disk.
function stop(reason){
 if(stopping)return;
 stopping=true;
 if(tick)clearInterval(tick);
 diag('daemon stopping',{reason,pid:process.pid});
 const closed=server.close();
 removeIfOwned(INFO,instanceId);
 removeIfOwned(LOCK,instanceId);
 closed.finally(()=>process.exit(0));
 setTimeout(()=>process.exit(0),2000).unref();
}

// Pending sessions keep the server up until they are submitted or expire (bounded by the session TTL). Otherwise it stays
// for idleMs after the last request, which covers the submit itself and a page reload. Results stay on disk regardless.
function idleCheck(){
 if(stopping)return;
 let counts;
 try{counts=store.sweep();}catch(e){diag('sweep failed',{error:String(e?.message||e)});return;}
 if(counts.pending>0)return;
 if(Date.now()-lastActivity<idleMs)return;
 stop('idle');
}

try{await server.start();}
catch(e){
 diag('daemon start failed',{error:String(e?.message||e)});
 removeIfOwned(LOCK,instanceId);
 process.exit(1);
}
writeJsonAtomic(INFO,{v:1,service:SERVICE,pid:process.pid,port:server.port,url:server.url,instance_id:instanceId,admin_token:adminToken,started_at:new Date().toISOString()});
tick=setInterval(idleCheck,Math.min(5000,Math.max(250,Math.floor(idleMs/4))));
diag('daemon listening',{url:server.url,pid:process.pid,idle_ms:idleMs});

process.on('SIGINT',()=>stop('SIGINT'));
process.on('SIGTERM',()=>stop('SIGTERM'));
if(process.platform!=='win32')process.on('SIGHUP',()=>{}); // survive the launching terminal or session going away
process.on('uncaughtException',(e)=>{diag('daemon error',{error:String(e?.message||e)});stop('uncaught exception');});
