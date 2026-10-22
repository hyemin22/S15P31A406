// Loopback-only HTTP server that serves planning-ui/index.html per session and stores submitted decisions.
// Runs inside the detached planning daemon (mock/planning-daemon.mjs); sessions are read from and written to the shared
// file store (mock/planning-store.mjs) on every request, so nothing is lost when an MCP process or this server restarts.
// Node.js built-in modules only. Never contacts GSCode, GitLab or RDS and never creates a project.
import http from 'node:http';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { validateDecisions } from './planning-decisions.mjs';
import { SESSION_ID } from './planning-store.mjs';

const here=path.dirname(fileURLToPath(import.meta.url));
const UI_DIR=path.resolve(here,'../planning-ui');
const HOST='127.0.0.1';
const MAX_BODY=16*1024;
const MCP_BRIDGE_TAG='<script type="module" src="./mcp-bridge.js"></script>';
export const SERVICE='gscode-planning';

const sha256=(s)=>crypto.createHash('sha256').update(s).digest();
const isLoopback=(addr)=>addr==='127.0.0.1'||addr==='::ffff:127.0.0.1'||addr==='::1';
const bearer=(req)=>(/^Bearer ([A-Za-z0-9_-]{43})$/.exec(req.headers.authorization||'')||[])[1];

// Reads the existing planning UI once and swaps only the MCP Apps bridge for the local one.
// The inline application script gets a per-response CSP nonce; nothing else in the UI changes.
function loadTemplate(){
 const html=fs.readFileSync(path.join(UI_DIR,'index.html'),'utf8');
 if(!html.includes(MCP_BRIDGE_TAG)||!html.includes('<script>\n'))throw new Error('planning-ui/index.html layout changed; update planning-local-server.mjs');
 return {html,bridge:fs.readFileSync(path.join(UI_DIR,'local-bridge.js'),'utf8')};
}

// instanceId and adminTokenHash identify this daemon: GET /healthz echoes instanceId, POST /admin/shutdown needs the admin token.
export function createPlanningServer({store,instanceId,adminTokenHash,port=0,log=()=>{},onActivity=()=>{},onShutdownRequest=()=>{}}){
 const template=loadTemplate();
 let server=null,origins=new Set(),hosts=new Set(),baseUrl='';

 function securityHeaders(res,extra={}){
  res.setHeader('Cache-Control','no-store');
  res.setHeader('X-Content-Type-Options','nosniff');
  res.setHeader('Referrer-Policy','no-referrer');
  res.setHeader('X-Frame-Options','DENY');
  res.setHeader('Cross-Origin-Opener-Policy','same-origin');
  res.setHeader('Cross-Origin-Resource-Policy','same-origin');
  for(const [k,v] of Object.entries(extra))res.setHeader(k,v);
 }
 function sendJson(res,status,body,headers={}){
  securityHeaders(res,{'Content-Type':'application/json; charset=utf-8',"Content-Security-Policy":"default-src 'none'; frame-ancestors 'none'",...headers});
  res.writeHead(status);res.end(JSON.stringify(body));
 }
 const fail=(res,status,code,message,extra={},headers={})=>sendJson(res,status,{error:{code,message},...extra},headers);

 // Same-origin only: no CORS headers are ever sent, and cross-site API calls are refused.
 function originAllowed(req,requireOrigin){
  const origin=req.headers.origin;
  if(origin===undefined)return !requireOrigin;
  if(!origins.has(origin))return false;
  const site=req.headers['sec-fetch-site'];
  return site===undefined||site==='same-origin';
 }
 // Control endpoints are for the local CLI/MCP process only: any browser-originated request is refused.
 const fromBrowser=(req)=>req.headers.origin!==undefined||req.headers['sec-fetch-site']!==undefined||req.headers['sec-fetch-mode']!==undefined;

 function readJson(req){
  return new Promise((resolve,reject)=>{
   const declared=Number(req.headers['content-length']);
   if(declared>MAX_BODY){reject(Object.assign(new Error('too large'),{status:413}));return;}
   let size=0;const chunks=[];
   req.on('data',c=>{size+=c.length;if(size>MAX_BODY){req.pause();reject(Object.assign(new Error('too large'),{status:413}));return;}chunks.push(c);});
   req.on('end',()=>{try{resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));}catch{reject(Object.assign(new Error('bad json'),{status:400}));}});
   req.on('error',reject);
  });
 }

 function servePage(res){
  const nonce=crypto.randomBytes(16).toString('base64');
  const html=template.html
   .replace('<script>\n',`<script nonce="${nonce}">\n`)
   .replace(MCP_BRIDGE_TAG,`<script nonce="${nonce}" src="./local-bridge.js"></script>`)
   .replace('<head>','<head><meta name="referrer" content="no-referrer">');
  securityHeaders(res,{
   'Content-Type':'text/html; charset=utf-8',
   'Content-Security-Policy':`default-src 'none'; script-src 'nonce-${nonce}'; style-src 'unsafe-inline'; img-src data: blob:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`,
  });
  res.writeHead(200);res.end(html);
 }

 async function handle(req,res){
  if(!isLoopback(req.socket.remoteAddress))return fail(res,403,'FORBIDDEN','loopback only');
  // Host check blocks DNS-rebinding pages that resolve an attacker domain to 127.0.0.1.
  if(!hosts.has(req.headers.host))return fail(res,403,'FORBIDDEN','invalid host');
  onActivity();
  const url=new URL(req.url,baseUrl);
  const parts=url.pathname.split('/').filter(Boolean);
  if(req.method==='OPTIONS')return fail(res,403,'FORBIDDEN','cross-origin requests are not allowed');

  // GET /healthz: lets the MCP process and the stop command confirm this is the daemon named in server.json.
  if(url.pathname==='/healthz'){
   if(req.method!=='GET')return fail(res,405,'METHOD_NOT_ALLOWED','GET only');
   if(fromBrowser(req))return fail(res,403,'FORBIDDEN','not available to browsers');
   return sendJson(res,200,{service:SERVICE,instance_id:instanceId,pid:process.pid});
  }
  // POST /admin/shutdown: admin bearer token from the owner-only server.json.
  if(url.pathname==='/admin/shutdown'){
   if(req.method!=='POST')return fail(res,405,'METHOD_NOT_ALLOWED','POST only');
   if(fromBrowser(req))return fail(res,403,'FORBIDDEN','not available to browsers');
   const t=bearer(req);
   if(!t||!crypto.timingSafeEqual(sha256(t),adminTokenHash))return fail(res,401,'UNAUTHENTICATED','admin token required');
   sendJson(res,202,{stopping:true,pid:process.pid});
   setImmediate(onShutdownRequest);
   return;
  }

  // GET /s/<id>/ (page) and /s/<id>/local-bridge.js. The page holds no secrets; the token stays in the URL fragment.
  if(parts[0]==='s'&&parts.length<=3){
   if(req.method!=='GET')return fail(res,405,'METHOD_NOT_ALLOWED','GET only');
   const session=SESSION_ID.test(parts[1]||'')?store.live(parts[1]):null;
   if(!session)return fail(res,404,'NOT_FOUND','세션이 없거나 만료되었습니다.');
   if(parts.length===2){
    if(url.pathname.endsWith('/'))return servePage(res);
    // Browsers keep the #token fragment across a redirect whose Location has none.
    securityHeaders(res,{Location:`/s/${parts[1]}/`});res.writeHead(308);return res.end();
   }
   if(parts[2]==='local-bridge.js'){
    securityHeaders(res,{'Content-Type':'text/javascript; charset=utf-8'});res.writeHead(200);return res.end(template.bridge);
   }
   return fail(res,404,'NOT_FOUND','not found');
  }

  // /api/sessions/<id>/(status|submit): bearer token + same-origin.
  if(parts[0]==='api'&&parts[1]==='sessions'&&parts.length===4){
   const [, , id,action]=parts;
   const session=SESSION_ID.test(id)?store.live(id):null;
   if(!session)return fail(res,404,'NOT_FOUND','세션이 없거나 만료되었습니다.');
   if(action==='status'&&req.method==='GET'){
    if(!originAllowed(req,false))return fail(res,403,'FORBIDDEN','origin not allowed');
    if(!store.authorize(session,bearer(req)))return fail(res,401,'UNAUTHENTICATED','유효한 세션 토큰이 필요합니다.');
    return sendJson(res,200,store.publicResult(session));
   }
   if(action==='submit'&&req.method==='POST'){
    if(!originAllowed(req,true))return fail(res,403,'FORBIDDEN','origin not allowed');
    if(!store.authorize(session,bearer(req)))return fail(res,401,'UNAUTHENTICATED','유효한 세션 토큰이 필요합니다.');
    if(!/^application\/json(;|$)/i.test(req.headers['content-type']||''))return fail(res,415,'UNSUPPORTED_MEDIA_TYPE','application/json only');
    let body;
    try{body=await readJson(req);}
    catch(e){return e.status===413?fail(res,413,'PAYLOAD_TOO_LARGE',`요청 본문은 ${MAX_BODY}바이트 이하여야 합니다.`,{},{Connection:'close'}):fail(res,400,'BAD_REQUEST','JSON 본문이 필요합니다.');}
    if(session.status==='completed')return fail(res,409,'ALREADY_SUBMITTED','이미 제출된 세션입니다. 처음 제출한 결과가 유지됩니다.');
    const v=validateDecisions(body?.decisions);
    if(!v.ok)return fail(res,422,'VALIDATION_ERROR','필수 항목 또는 값이 올바르지 않습니다.',{errors:v.errors});
    // The store re-reads the file after the async body read, so a concurrent or expired submit cannot win.
    const r=store.complete(id,v.decisions);
    if(r.error==='ALREADY_SUBMITTED')return fail(res,409,'ALREADY_SUBMITTED','이미 제출된 세션입니다. 처음 제출한 결과가 유지됩니다.');
    if(r.error)return fail(res,404,'NOT_FOUND','세션이 없거나 만료되었습니다.');
    return sendJson(res,200,{accepted:true,...store.publicResult(r.session)});
   }
   return fail(res,405,'METHOD_NOT_ALLOWED','method not allowed');
  }
  return fail(res,404,'NOT_FOUND','not found');
 }

 return {
  async start(){
   if(server)return baseUrl;
   server=http.createServer((req,res)=>{handle(req,res).catch(e=>{log('request error',{error:String(e?.message||e)});if(!res.headersSent)fail(res,500,'INTERNAL','internal error');else res.destroy();});});
   server.requestTimeout=15000;server.headersTimeout=10000;server.keepAliveTimeout=5000;server.maxHeadersCount=50;
   await new Promise((resolve,reject)=>{server.once('error',reject);server.listen(port,HOST,()=>{server.off('error',reject);resolve();});});
   const p=server.address().port;
   baseUrl=`http://${HOST}:${p}`;
   origins=new Set([baseUrl,`http://localhost:${p}`]);
   hosts=new Set([`${HOST}:${p}`,`localhost:${p}`]);
   log('local planning server listening',{url:baseUrl});
   return baseUrl;
  },
  get url(){return baseUrl;},
  get port(){return server?server.address()?.port:0;},
  // Stops accepting connections synchronously; the promise settles once open connections are gone.
  close(){
   if(!server)return Promise.resolve();
   const s=server;server=null;
   const done=new Promise(r=>s.close(()=>r()));
   s.closeAllConnections?.();
   return done;
  },
 };
}

// Opens the URL only where a desktop browser launcher is known to exist. Returns whether a launch was attempted;
// it cannot confirm that a window actually appeared.
export function tryOpenBrowser(url,{env=process.env,platform=process.platform}={}){
 if(env.GSCODE_PLANNING_OPEN_BROWSER==='0')return {attempted:false,reason:'disabled by GSCODE_PLANNING_OPEN_BROWSER=0'};
 let cmd,args;
 if(platform==='win32'){cmd=path.join(env.SystemRoot||'C:\\Windows','System32','rundll32.exe');args=['url.dll,FileProtocolHandler',url];}
 else if(platform==='darwin'){cmd='open';args=[url];}
 else if(platform==='linux'&&(env.DISPLAY||env.WAYLAND_DISPLAY)){cmd='xdg-open';args=[url];}
 else return {attempted:false,reason:'no desktop browser launcher detected'};
 try{
  const child=spawn(cmd,args,{detached:true,stdio:'ignore',windowsHide:true,shell:false});
  child.on('error',()=>{});child.unref();
  return {attempted:true};
 }catch(e){return {attempted:false,reason:String(e?.message||e)};}
}
