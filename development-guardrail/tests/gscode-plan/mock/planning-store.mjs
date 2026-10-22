// File-backed planning sessions shared by the MCP stdio server (creates, reads) and the local planning daemon (serves, submits).
// One JSON file per session, written atomically (temp file + rename). Only a SHA-256 of each access token is stored.
// Node.js built-in modules only. Never contacts GSCode, GitLab or RDS and never creates a project.
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export const SESSION_ID=/^ps_[0-9a-f]{32}$/;
export const TOKEN=/^[A-Za-z0-9_-]{43}$/;
const SESSION_FILE=/^(ps_[0-9a-f]{32})\.json$/;
const RETRY_CODES=new Set(['EPERM','EACCES','EBUSY']);
const sha256hex=(s)=>crypto.createHash('sha256').update(s).digest('hex');
const sleepSync=(ms)=>Atomics.wait(new Int32Array(new SharedArrayBuffer(4)),0,0,ms);
export const envMs=(v,d)=>{const n=Number(v);return Number.isFinite(n)&&n>0?n:d;};

// Per-user location: %LOCALAPPDATA% on Windows (user-only ACL), otherwise a uid-suffixed directory under the temp dir.
export function defaultStateDir(env=process.env){
 if(env.GSCODE_PLANNING_STATE_DIR)return path.resolve(env.GSCODE_PLANNING_STATE_DIR);
 if(process.platform==='win32'&&env.LOCALAPPDATA)return path.join(env.LOCALAPPDATA,'gscode-planning');
 return path.join(os.tmpdir(),`gscode-planning-${os.userInfo().uid}`);
}

// Owner-only directory (0700 on POSIX; on Windows it inherits the per-user profile ACL). Refuses symlinks and foreign owners.
export function ensurePrivateDir(dir){
 fs.mkdirSync(dir,{recursive:true,mode:0o700});
 const st=fs.lstatSync(dir);
 if(st.isSymbolicLink()||!st.isDirectory())throw new Error('planning state path is not a plain directory');
 if(process.platform!=='win32'){
  if(typeof process.getuid==='function'&&st.uid!==process.getuid())throw new Error('planning state directory is owned by another user');
  if((st.mode&0o077)!==0)fs.chmodSync(dir,0o700);
 }
 return dir;
}

// Readers never see a half-written file: the temp file is created exclusively (0600) and renamed over the target.
export function writeJsonAtomic(file,value){
 const tmp=`${file}.${process.pid}.${crypto.randomBytes(6).toString('hex')}.tmp`;
 fs.writeFileSync(tmp,JSON.stringify(value),{mode:0o600,flag:'wx'});
 // Windows can briefly refuse to replace a file another process has open; retry for up to ~400ms.
 for(let i=0;;i++){
  try{fs.renameSync(tmp,file);return;}
  catch(e){
   if(i<40&&RETRY_CODES.has(e.code)){sleepSync(10);continue;}
   try{fs.unlinkSync(tmp);}catch{}
   throw e;
  }
 }
}

export function readJson(file){
 for(let i=0;;i++){
  try{return JSON.parse(fs.readFileSync(file,'utf8'));}
  catch(e){
   if(e.code==='ENOENT'||e instanceof SyntaxError)return null;
   if(i<40&&RETRY_CODES.has(e.code)){sleepSync(10);continue;}
   throw e;
  }
 }
}

export function unlinkQuiet(file){try{fs.unlinkSync(file);return true;}catch{return false;}}

// Pending sessions live ttlMs from creation. A submitted result is kept resultTtlMs from submission so the Agent can read it
// after the browser and MCP connection are gone. Expired sessions become data-free tombstones (so the tools can answer
// "expired" rather than "not_found") and are deleted tombstoneMs later.
export function createStore({dir=defaultStateDir(),ttlMs=30*60*1000,resultTtlMs=60*60*1000,tombstoneMs=24*60*60*1000,maxSessions=50,log=()=>{}}={}){
 const sessionsDir=path.join(dir,'sessions');
 let ready=false;
 function init(){if(!ready){ensurePrivateDir(dir);ensurePrivateDir(sessionsDir);ready=true;}}
 const fileOf=(id)=>typeof id==='string'&&SESSION_ID.test(id)?path.join(sessionsDir,id+'.json'):null;

 // Reads one session, first turning an overdue one into a tombstone (token hash and decisions dropped) or purging an old tombstone.
 function load(id,now=Date.now()){
  const file=fileOf(id);if(!file)return null;
  init();
  const s=readJson(file);
  if(!s||s.session_id!==id)return null;
  if(s.status==='expired'){
   if(s.purge_at<=now){unlinkQuiet(file);return null;}
   return s;
  }
  if(!(s.expires_at>now)){
   const t={v:1,session_id:id,status:'expired',expired_at:now,purge_at:now+tombstoneMs};
   writeJsonAtomic(file,t);
   log('session expired',{session_id:id});
   return t;
  }
  return s;
 }

 function sweep(now=Date.now()){
  init();
  const counts={pending:0,completed:0};
  for(const name of fs.readdirSync(sessionsDir)){
   if(name.endsWith('.tmp')){
    const full=path.join(sessionsDir,name);
    try{if(now-fs.statSync(full).mtimeMs>60000)unlinkQuiet(full);}catch{}
    continue;
   }
   const m=SESSION_FILE.exec(name);if(!m)continue;
   let s;try{s=load(m[1],now);}catch{continue;}
   if(s&&(s.status==='pending'||s.status==='completed'))counts[s.status]++;
  }
  return counts;
 }

 function publicResult(s){
  return {session_id:s.session_id,status:s.status,expires_at:new Date(s.expires_at).toISOString(),
   ...(s.status==='completed'?{submitted_at:s.submitted_at,decisions:structuredClone(s.decisions)}:{}),project_created:false};
 }

 return {
  dir,
  sweep,
  // Issues a fresh unguessable session id and access token. The token is returned once and never written to disk.
  create(now=Date.now()){
   const c=sweep(now);
   if(c.pending+c.completed>=maxSessions)throw Object.assign(new Error('too many active planning sessions'),{code:'RESOURCE_EXHAUSTED'});
   const id='ps_'+crypto.randomBytes(16).toString('hex');
   const token=crypto.randomBytes(32).toString('base64url');
   writeJsonAtomic(fileOf(id),{v:1,session_id:id,token_sha256:sha256hex(token),status:'pending',decisions:null,submitted_at:null,
    created_at:now,expires_at:now+ttlMs,result_ttl_ms:resultTtlMs});
   log('session created',{session_id:id});
   return {session_id:id,token,expires_at:new Date(now+ttlMs).toISOString()};
  },
  remove(id){const f=fileOf(id);if(f)unlinkQuiet(f);},
  // Pending or completed session, or null when it does not exist or has expired.
  live(id){const s=load(id);return s&&s.status!=='expired'?s:null;},
  authorize(s,token){
   if(typeof token!=='string'||!TOKEN.test(token)||typeof s?.token_sha256!=='string'||!/^[0-9a-f]{64}$/.test(s.token_sha256))return false;
   return crypto.timingSafeEqual(Buffer.from(sha256hex(token),'hex'),Buffer.from(s.token_sha256,'hex'));
  },
  // Synchronous read-check-write, so two submissions handled by the daemon's event loop cannot both win.
  complete(id,decisions,now=Date.now()){
   const s=load(id,now);
   if(!s||s.status==='expired')return {error:'NOT_FOUND'};
   if(s.status==='completed')return {error:'ALREADY_SUBMITTED'};
   const next={...s,status:'completed',decisions,submitted_at:new Date(now).toISOString(),expires_at:now+(s.result_ttl_ms||resultTtlMs)};
   writeJsonAtomic(fileOf(id),next);
   log('session submitted',{session_id:id});
   return {session:next};
  },
  publicResult,
  result(id){
   const s=load(id);
   if(!s)return {session_id:id,status:'not_found',project_created:false};
   if(s.status==='expired')return {session_id:id,status:'expired',project_created:false};
   return publicResult(s);
  },
 };
}
