// Dependency-free MCP stdio mock, intended solely for local GSCode skill tests.
import readline from 'node:readline';
const scenario = process.env.GSCODE_SCENARIO || 'ready';
const dataScenario = process.env.GSCODE_DATA_SCENARIO || 'pending';
let created = new Map();
let statuses = new Map();
const toolDefs = [
  ['search_similar_apps', {query:'string'}],
  ['search_data_sources', {query:'string'}],
  ['get_rules', {}], ['get_rule',{rule_id:'string',policy_set_id:'string',policy_set_version:'string'}],
  ['create_project',{name:'string',project_type:'string',visibility:'string',plan:'string',template_id:'string',idempotency_key:'string'}],
  ['get_project_creation_status',{project_id:'string'}],
  ['request_dev_deploy',{project_id:'string',source_ref:'string'}],
  ['get_dev_deploy_status',{deployment_id:'string'}],
  ['get_connection_status',{}],
];
function schema(fields){return {type:'object',properties:Object.fromEntries(Object.entries(fields).map(([k,v])=>[k,{type:v}])),required:Object.keys(fields),additionalProperties:true};}
function error(code,message){return {error:{code,message,retryable:false}};}
// create_project input validation, imitating Spring Validation on the platform side. Mock rules and Mock error shapes only:
// the real rules and response format are not agreed (contracts/create-project-validation.md).
// GSCODE_CREATE_SCENARIO (comma list): name-too-long, name-pattern, visibility-narrowed, key-uuid, template-invalid, type-platform-codes
// GSCODE_VALIDATION_SHAPE: details (default, error.details[]) / spring-errors (top-level errors[], camelCase) / message-only
const createRules=new Set((process.env.GSCODE_CREATE_SCENARIO||'').split(',').filter(Boolean));
const validationShape=process.env.GSCODE_VALIDATION_SHAPE||'details';
const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const CAMEL={project_type:'projectType',template_id:'templateId',idempotency_key:'idempotencyKey'};
function validateCreate(a){
 const errs=[];const bad=(field,constraint,hints={})=>errs.push({field,constraint,...hints});
 for(const k of ['name','project_type','visibility','plan','template_id','idempotency_key']) if(typeof a[k]!=='string'||!a[k].trim())bad(k,'NotBlank');
 if(errs.length)return validationError(errs);
 const nameMax=createRules.has('name-too-long')?8:100;
 if(a.name.length>nameMax||/[\r\n]/.test(a.name))bad('name','Size',{max:nameMax});
 else if(createRules.has('name-pattern')&&!/^[a-z0-9-]+$/.test(a.name))bad('name','Pattern',{pattern:'^[a-z0-9-]+$'});
 const types=createRules.has('type-platform-codes')?['FE_ONLY','FE_BE']:['frontend','fullstack'];
 if(!types.includes(a.project_type))bad('project_type','AllowedValues',{allowed_values:types});
 const vis=createRules.has('visibility-narrowed')?['INTERNAL_MOCK']:['INTERNAL_MOCK','DEPARTMENT_MOCK'];
 if(!vis.includes(a.visibility))bad('visibility','AllowedValues',{allowed_values:vis});
 if(a.plan.length>200000)bad('plan','Size',{max:200000});
 if(createRules.has('template-invalid')||a.template_id!=='template-mock')bad('template_id','ExistingTemplate');
 if(createRules.has('key-uuid')&&!UUID.test(a.idempotency_key))bad('idempotency_key','Pattern',{format:'uuid'});
 return errs.length?validationError(errs):null;
}
function validationError(errs){
 const base={code:'VALIDATION_ERROR',message:'Mock validation failed',retryable:false};
 if(validationShape==='message-only')return {error:{...base,message:'Validation failed for object createProjectRequest. Error count: '+errs.length}};
 if(validationShape==='spring-errors')return {error:base,status:400,errors:errs.map(e=>({field:CAMEL[e.field]||e.field,code:e.constraint,defaultMessage:'must be valid',rejectedValue:'(Mock)'}))};
 return {error:{...base,details:errs.map(e=>({...e,message:'Mock rule'}))}};
}
function dispatch(name,a){
 if(name==='search_similar_apps') return scenario==='apps-unavailable'?error('UNAVAILABLE','search down'):{apps:scenario==='no-apps'?[]:[{app_id:'app-10',name:'업무 대시보드',description:'Mock 샘플',features:['집계'],status:'ACTIVE'}],matched_count:scenario==='no-apps'?0:1};
 if(name==='search_data_sources'){
  // GSCODE_DATA_SCENARIO: pending (default) / approved / approved-write / none / forbidden / unavailable. Mock values only.
  if(dataScenario==='unavailable')return error('UNAVAILABLE','data source search down');
  if(dataScenario==='forbidden')return error('FORBIDDEN','no permission to list data sources');
  if(dataScenario==='none')return {sources:[]};
  const access=dataScenario.startsWith('approved')?'APPROVED':'PENDING',ops=dataScenario==='approved-write'?['READ','WRITE']:['READ'];
  return {sources:[{data_source_id:'ds-1',name:'예시 데이터',description:'Mock 전용',target:'analytics',access_status:access,allowed_operations:ops}]};
 }
 if(name==='get_rules') return scenario==='rules-unavailable'?error('UNAVAILABLE','policy unavailable'):{policy_set_id:'ps-1',policy_set_version:'1.0',approval_status:'APPROVED',rules:[{rule_id:'G-01',rule_version:'1',title:'비밀정보 금지',severity:'BLOCK',scope:['frontend','fullstack'],summary:'비밀정보는 코드에 기록하지 않는다',detail_available:true}]};
 if(name==='get_rule') return a.rule_id!=='G-01'?error('NOT_FOUND','missing rule'):{rule_id:'G-01',rule_version:'1',policy_set_id:'ps-1',policy_set_version:'1.0',title:'비밀정보 금지',severity:'BLOCK',scope:['frontend','fullstack'],text:'소스 코드와 매니페스트에 인증정보를 기록하지 않는다.',examples:{valid:'환경 변수 참조',invalid:'비밀키 하드코딩'},remediation:{message:'비밀정보를 제거하세요',auto_fix_allowed:false}};
 if(name==='get_connection_status') return scenario==='unauthenticated'?error('UNAUTHENTICATED','not logged in'):scenario==='connection-unavailable'?error('UNAVAILABLE','connection down'):{connected:true,authenticated:true,available_tools:toolDefs.map(([name])=>name)};
 if(name==='request_dev_deploy') {if(!a.project_id||!a.source_ref)return error('VALIDATION_ERROR','project_id and source_ref required');if(scenario==='deploy-blocked')return error('BLOCKED','central checks failed');return {deployment_id:'dep-mock-001',status:'QUEUED'};}
 if(name==='get_dev_deploy_status') {if(a.deployment_id!=='dep-mock-001')return error('NOT_FOUND','deployment not found');if(scenario==='deploy-failed')return {deployment_id:a.deployment_id,status:'FAILED',reason:'Mock CI policy fail',failed_rule_ids:['G-01']};return {deployment_id:a.deployment_id,status:'SUCCEEDED'};}
 if(name==='create_project'){
  const invalid=validateCreate(a);if(invalid)return invalid;
  const key=a.idempotency_key, fingerprint=JSON.stringify([a.name,a.project_type,a.visibility,a.plan,a.template_id]);
  if(created.has(key)) { const prior=created.get(key);return prior.fingerprint===fingerprint?prior.result:error('IDEMPOTENCY_CONFLICT','same key different request'); }
  let status=scenario==='ready-immediate'?'READY':'CREATING';
  const result={project_id:'proj-mock-001',status,...(status==='READY'?{repo_url:'https://gitlab.example.invalid/demo.git'}:{}),template_id:a.template_id,policy_set_id:'ps-1',policy_set_version:'1.0'};
  created.set(key,{fingerprint,result});statuses.set(result.project_id,{count:0});return result;
 }
 if(name==='get_project_creation_status'){
  if(!statuses.has(a.project_id))return error('NOT_FOUND','unknown project');
  const s=statuses.get(a.project_id);s.count++;
  if(scenario==='status-unavailable')return error('UNAVAILABLE','status service down');
  if(scenario==='creating-only')return {project_id:a.project_id,status:'CREATING'};
  if(scenario==='failed')return {project_id:a.project_id,status:'FAILED',error:{code:'PROVISIONING_FAILED',message:'Mock GitLab failure',retryable:true}};
  return {project_id:a.project_id,status:'READY',repo_url:'https://gitlab.example.invalid/demo.git',updated_at:'2026-10-20T00:00:00Z'};
 }
 return error('NOT_FOUND','unknown tool');
}
function send(o){process.stdout.write(JSON.stringify(o)+'\n');}
const rl=readline.createInterface({input:process.stdin,crlfDelay:Infinity});
rl.on('line',line=>{let m;try{m=JSON.parse(line)}catch{return}if(!m.method)return;
 let result;
 if(m.method==='initialize') result={protocolVersion:'2025-03-26',capabilities:{tools:{}},serverInfo:{name:'gscode-mock',version:'0.1.0'}};
 else if(m.method==='ping')result={};
 else if(m.method==='tools/list')result={tools:toolDefs.map(([name,fields])=>({name,description:`Mock only: ${name}`,inputSchema:schema(fields)}))};
 else if(m.method==='tools/call') {let v=dispatch(m.params?.name,m.params?.arguments||{});result={content:[{type:'text',text:JSON.stringify(v)}],isError:!!v.error};}
 else if(m.method.startsWith('notifications/'))return;
 else {if(m.id!==undefined)send({jsonrpc:'2.0',id:m.id,error:{code:-32601,message:'Method not found'}});return;}
 if(m.id!==undefined)send({jsonrpc:'2.0',id:m.id,result});
});
