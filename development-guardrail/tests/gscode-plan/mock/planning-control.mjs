// Finds, starts and stops the detached local planning daemon (mock/planning-daemon.mjs) for one state directory.
// The daemon is identified by server.json (pid, port, random instance_id) and confirmed over GET /healthz. This module never
// signals a pid: it can only stop a daemon that authenticates as the one in server.json, so it cannot end another Node.js process.
//   node mock/planning-control.mjs status|start|stop
import http from 'node:http';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { defaultStateDir, ensurePrivateDir, readJson, unlinkQuiet } from './planning-store.mjs';
import { SERVICE } from './planning-local-server.mjs';

const here=path.dirname(fileURLToPath(import.meta.url));
const DAEMON=path.join(here,'planning-daemon.mjs');
const sleep=(ms)=>new Promise(r=>setTimeout(r,ms));
export const statePaths=(dir)=>({info:path.join(dir,'server.json'),lock:path.join(dir,'server.lock')});

// Existence check only (signal 0 never delivers a signal). EPERM means the pid exists but belongs to someone else.
export function isPidAlive(pid){
 if(!Number.isInteger(pid)||pid<=0)return false;
 try{process.kill(pid,0);return true;}catch(e){return e.code==='EPERM';}
}

// Deletes a state file only if it still names this instance, so a newer daemon's files are never removed.
export function removeIfOwned(file,instanceId){
 const cur=readJson(file);
 if(cur&&cur.instance_id===instanceId)unlinkQuiet(file);
}

function call(info,method,pathname,{token,timeoutMs=1500}={}){
 return new Promise((resolve)=>{
  if(!Number.isInteger(info?.port)||info.port<=0||info.port>65535)return resolve(null);
  const req=http.request({host:'127.0.0.1',port:info.port,method,path:pathname,timeout:timeoutMs,agent:false,
   headers:token?{Authorization:'Bearer '+token}:{}},res=>{
   let body='';res.setEncoding('utf8');
   res.on('data',c=>{if(body.length<4096)body+=c;});
   res.on('end',()=>{let json=null;try{json=JSON.parse(body);}catch{}resolve({status:res.statusCode,json});});
  });
  req.on('timeout',()=>req.destroy());
  req.on('error',()=>resolve(null));
  req.end();
 });
}

export async function checkHealth(info,timeoutMs){
 if(!info||typeof info.instance_id!=='string')return false;
 const r=await call(info,'GET','/healthz',{timeoutMs});
 return !!r&&r.status===200&&r.json?.service===SERVICE&&r.json.instance_id===info.instance_id&&r.json.pid===info.pid;
}

const publicInfo=(i)=>({url:i.url,port:i.port,pid:i.pid,instance_id:i.instance_id}); // never the admin token

export async function daemonStatus({dir=defaultStateDir()}={}){
 const info=readJson(statePaths(dir).info);
 if(!info)return {running:false};
 return await checkHealth(info)?{running:true,...publicInfo(info)}:{running:false,stale_state:true,pid_alive:isPidAlive(info.pid)};
}

// Reuses a healthy daemon or starts one, detached from this process (own process group, no console, stdio ignored, unref'd),
// so it keeps serving after the MCP stdio connection and its process are gone.
export async function ensureDaemon({dir=defaultStateDir(),env=process.env,timeoutMs=8000}={}){
 ensurePrivateDir(dir);
 const {info:INFO}=statePaths(dir);
 let info=readJson(INFO);
 if(info&&await checkHealth(info))return {...publicInfo(info),reused:true};
 const child=spawn(process.execPath,[DAEMON],{detached:true,stdio:'ignore',windowsHide:true,cwd:here,env:{...env,GSCODE_PLANNING_STATE_DIR:dir}});
 child.on('error',()=>{});
 child.unref();
 // Another MCP process may start one at the same moment; the daemon's lock lets only one win and both callers find it here.
 const deadline=Date.now()+timeoutMs;
 while(Date.now()<deadline){
  await sleep(50);
  info=readJson(INFO);
  if(info&&await checkHealth(info))return {...publicInfo(info),reused:info.pid!==child.pid};
 }
 throw Object.assign(new Error('local planning server did not start'),{code:'UNAVAILABLE'});
}

export async function stopDaemon({dir=defaultStateDir(),timeoutMs=5000}={}){
 const {info:INFO,lock:LOCK}=statePaths(dir);
 const info=readJson(INFO);
 if(!info)return {stopped:false,running:false,reason:'not running'};
 if(await checkHealth(info)){
  const r=await call(info,'POST','/admin/shutdown',{token:info.admin_token});
  if(!r||r.status!==202)return {stopped:false,running:true,reason:'shutdown refused',pid:info.pid};
  const deadline=Date.now()+timeoutMs;
  while(Date.now()<deadline){
   if(!isPidAlive(info.pid)&&!(await call(info,'GET','/healthz',{timeoutMs:300})))return {stopped:true,pid:info.pid,port:info.port};
   await sleep(50);
  }
  return {stopped:false,running:true,reason:'timed out waiting for exit',pid:info.pid};
 }
 // Not answering as this daemon: drop the stale state files, but never signal the pid (it may now be an unrelated process).
 removeIfOwned(INFO,info.instance_id);removeIfOwned(LOCK,info.instance_id);
 return {stopped:false,running:false,reason:isPidAlive(info.pid)?`stale state removed; pid ${info.pid} is not this planning server and was left untouched`:'stale state removed'};
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)){
 const cmd=process.argv[2];
 const run={status:daemonStatus,start:ensureDaemon,stop:stopDaemon}[cmd];
 if(!run){process.stderr.write('usage: node mock/planning-control.mjs <status|start|stop>\n');process.exit(2);}
 try{process.stdout.write(JSON.stringify(await run())+'\n');}
 catch(e){process.stderr.write(`${cmd} failed: ${e?.message||e}\n`);process.exit(1);}
}
