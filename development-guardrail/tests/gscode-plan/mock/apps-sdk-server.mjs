// Official MCP SDK server. This mock NEVER calls actual GSCode, GitLab or RDS.
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js';
import { registerAppTool, registerAppResource, RESOURCE_MIME_TYPE } from '@modelcontextprotocol/ext-apps/server';
import { z } from 'zod';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateDecisions } from './planning-decisions.mjs';
import { tryOpenBrowser } from './planning-local-server.mjs';
import { createStore, defaultStateDir, envMs } from './planning-store.mjs';
import { ensureDaemon } from './planning-control.mjs';
import { createDiag } from './diag.mjs';
const here=path.dirname(fileURLToPath(import.meta.url));
const URI='ui://gscode/planning/index.html';
const server=new McpServer({name:'gscode-planning-mcp-app',version:'0.5.0'});
// TEMP MCP Apps diagnostics (mock/diag.mjs). Logs summaries, never tokens, full bodies or HTML.
const UI_EXT='io.modelcontextprotocol/ui';
// source=host unless a hand-made test client sets GSCODE_DIAG_SOURCE (e.g. =test); client= is clientInfo.name from initialize.
const diag=createDiag(process.env.GSCODE_DIAG_SOURCE||'host');
const clip=(v,n=500)=>{const s=JSON.stringify(v);return s===undefined?'(absent)':s.length>n?s.slice(0,n)+'…(truncated)':s;};
function diagIncoming(msg){
 if(!msg||typeof msg.method!=='string')return;
 const p=msg.params||{};
 if(msg.method==='initialize'){
  const caps=p.capabilities||{},ext=caps.extensions;
  diag.setClient(typeof p.clientInfo?.name==='string'?p.clientInfo.name:'(absent)');
  diag('initialize',{
   id:msg.id,protocolVersion:p.protocolVersion??'(absent)',
   clientInfo:p.clientInfo?{name:p.clientInfo.name,title:p.clientInfo.title,version:p.clientInfo.version}:'(absent)',
   capabilityKeys:Object.keys(caps),
   extensionKeys:ext&&typeof ext==='object'?Object.keys(ext):'(absent)',
   uiExtensionDeclared:!!(ext&&typeof ext==='object'&&UI_EXT in ext),
   uiExtension:ext&&typeof ext==='object'&&UI_EXT in ext?clip(ext[UI_EXT]):'(absent)'
  });
 }
 else if(msg.method==='resources/list')diag('resources/list received',{id:msg.id});
 else if(msg.method==='resources/read')diag('resources/read received',{id:msg.id,uri:typeof p.uri==='string'?p.uri:'(absent)'});
 else if(msg.method==='tools/call')diag('tools/call received',{id:msg.id,name:typeof p.name==='string'?p.name:'(absent)'});
}
const selections=new Map();
const decisionSchema=z.object({
 selected_features:z.array(z.enum(['trend','departments','kpi','table'])).min(1),
 similar_app_decision:z.enum(['new','reuse','review','extend']),
 similar_reviewed:z.boolean(),preview_confirmed:z.boolean(),
 design_choice:z.enum(['recommend','custom']),design_notes:z.string(),
 data_kind:z.enum(['internal','public','file','none']),
 file_usage:z.string(),data_operation:z.enum(['read_only','write_requested']),
 requested_scope:z.enum(['own_department','all_departments','undecided']),
 project_name:z.string().min(1),policy_confirmed:z.boolean(),plan_review_confirmed:z.boolean(),mock:z.literal(true)
});
// Local browser fallback: each open_planning_ui call gets its own session in the shared file store, served by the detached
// local planning daemon (mock/planning-daemon.mjs). Neither depends on this process, so the browser UI keeps working after the
// host closes this MCP connection, and get_planning_result in a later MCP process reads the same session_id.
const store=createStore({
 dir:defaultStateDir(),
 ttlMs:envMs(process.env.GSCODE_PLANNING_TTL_MS,30*60*1000),
 resultTtlMs:envMs(process.env.GSCODE_PLANNING_RESULT_TTL_MS,60*60*1000),
 tombstoneMs:envMs(process.env.GSCODE_PLANNING_TOMBSTONE_MS,24*60*60*1000),
 log:(event,data)=>diag('planning '+event,data),
});
const json=(v,isError=false)=>({content:[{type:'text',text:JSON.stringify(v)}],...(isError?{isError:true}:{})});
registerAppTool(server,'open_planning_ui',{
 title:'GSCode 기획 화면 열기',
 description:'Open the GSCode interactive planning UI; mock only, never create a project. Returns a local browser URL and session_id; after the user submits in the browser and says "선택 완료", call get_planning_result.',
 inputSchema:z.object({}),_meta:{ui:{resourceUri:URI}}
},async()=>{
 diag('open_planning_ui called');
 let session,daemon;
 try{
  // The session file is written before the daemon is checked, so a daemon that is about to go idle sees it as pending.
  session=store.create();
  daemon=await ensureDaemon({dir:store.dir});
 }catch(e){
  if(session)store.remove(session.session_id);
  diag('open_planning_ui failed',{error:String(e?.message||e)});
  return json({error:{code:e.code||'UNAVAILABLE',message:'로컬 기획 화면을 시작하지 못했습니다.',retryable:true},project_created:false},true);
 }
 const url=`${daemon.url}/s/${session.session_id}/#token=${session.token}`;
 const browser=tryOpenBrowser(url);
 diag('open_planning_ui succeeded',{resourceUri:URI,session_id:session.session_id,browser_open_attempted:browser.attempted,server_reused:daemon.reused,server_pid:daemon.pid});
 return json({
  mock:true,ui_mode:'local_browser',session_id:session.session_id,url,expires_at:session.expires_at,
  browser_open_attempted:browser.attempted,...(browser.reason?{browser_not_opened_reason:browser.reason}:{}),
  server_reused:daemon.reused,project_created:false,
  instructions:"사용자에게 url을 클릭 가능한 링크로 그대로 보여 주세요(자동으로 열렸는지는 확인할 수 없음). 사용자가 브라우저에서 제출한 뒤 채팅에 '선택 완료'라고 말하면 get_planning_result(session_id)를 호출하세요. 제출은 create_project 승인이 아닙니다.",
 });
});
server.registerTool('get_planning_result',{
 title:'기획 선택 결과 조회(Mock)',
 description:'Read the decisions submitted from the local planning UI for a session_id. Returns status pending|completed|expired|not_found. Read-only; never creates a project.',
 inputSchema:{session_id:z.string().max(64)},
},async({session_id})=>{
 const r=store.result(session_id);
 diag('get_planning_result',{session_id:typeof session_id==='string'?session_id.slice(0,64):'(absent)',status:r.status});
 const next={
  pending:"아직 제출되지 않았습니다. 사용자에게 브라우저에서 'AI에게 선택 내용 전달'을 눌렀는지 확인하세요.",
  completed:'decisions를 PLAN.md 초안에 반영하세요. 이 결과는 create_project 승인이 아니며 별도의 명시적 최종 승인이 필요합니다.',
  expired:'세션이 만료되었습니다. open_planning_ui로 새 세션을 여세요.',
  not_found:'세션을 찾을 수 없습니다. session_id가 맞는지 확인하고, 보관 기간이 지나 삭제되었다면 open_planning_ui로 새 세션을 여세요.',
 }[r.status];
 return json({...r,next_step:next});
});
registerAppResource(server,'GSCode Planning UI',URI,{mimeType:RESOURCE_MIME_TYPE},async(uri)=>{
 try{
  const text=await fs.readFile(path.resolve(here,'../dist/mcp-app.html'),'utf8');
  diag('resources/read served',{uri:String(uri),mimeType:RESOURCE_MIME_TYPE,chars:text.length});
  return {contents:[{uri:URI,mimeType:RESOURCE_MIME_TYPE,text}]};
 }catch(e){diag('resources/read failed',{uri:String(uri),error:String(e?.message||e)});throw e;}
});
server.registerTool('submit_planning_decisions',{
 title:'기획 선택값 제출(Mock)',description:'Accept validated selection data from the UI; no side effects on GSCode or GitLab.',
 inputSchema:{decisions:decisionSchema},_meta:{ui:{visibility:['app']}}
},async({decisions})=>{
 // Same server-side rules as the local browser path (mock/planning-decisions.mjs).
 const v=validateDecisions(decisions);
 if(!v.ok)return {isError:true,content:[{type:'text',text:JSON.stringify({accepted:false,reason:v.errors[0].message,errors:v.errors})}]};
 const id='mock-planning-'+(selections.size+1);selections.set(id,v.decisions);
 return {content:[{type:'text',text:JSON.stringify({accepted:true,submission_id:id,decisions:v.decisions,project_created:false})}]};
});
// Exiting here does not touch the local planning daemon or the session files: the browser UI and results outlive this process.
let shuttingDown=false;
function shutdown(reason){
 if(shuttingDown)return;shuttingDown=true;
 diag('shutdown',{reason});
 process.exit(0);
}
process.stdin.on('end',()=>shutdown('stdin end'));
process.stdin.on('close',()=>shutdown('stdin close'));
process.on('SIGINT',()=>shutdown('SIGINT'));
process.on('SIGTERM',()=>shutdown('SIGTERM'));
const transport=new StdioServerTransport();
// Protocol.connect() chains a pre-existing transport.onmessage, so this observes raw requests without altering them.
transport.onmessage=(msg)=>{try{diagIncoming(msg);}catch(e){diag('diag error',{error:String(e?.message||e)});}};
diag('server starting',{pid:process.pid,node:process.version});
await server.connect(transport);
