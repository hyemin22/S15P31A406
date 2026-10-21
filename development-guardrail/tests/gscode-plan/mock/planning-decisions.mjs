// Dependency-free server-side validation of planning UI decisions.
// Mirrors validate() in planning-ui/index.html so the server never trusts the browser's checks.
export const DECISION_ENUMS={
 selected_features:['trend','departments','kpi','table'],
 similar_app_decision:['new','reuse','review','extend'],
 design_choice:['recommend','custom'],
 data_kind:['internal','public','file','none'],
 file_usage:['planning_only','runtime_upload'],
 data_operation:['read_only','write_requested'],
 requested_scope:['own_department','all_departments','undecided'],
};
const BOOLEAN_KEYS=['similar_reviewed','preview_confirmed','policy_confirmed','plan_review_confirmed'];
const STRING_KEYS=['design_notes','project_name'];
const ALLOWED_KEYS=new Set([...Object.keys(DECISION_ENUMS),...BOOLEAN_KEYS,...STRING_KEYS,'mock']);
const MAX_NOTES=1000,MAX_NAME=100;
// Control characters (except tab/newline in notes) are never valid user text.
const CONTROL=/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/;

// Returns {ok:true,decisions} with a normalized copy, or {ok:false,errors:[{field,message}]}.
export function validateDecisions(input){
 const errors=[];const err=(field,message)=>errors.push({field,message});
 if(!input||typeof input!=='object'||Array.isArray(input))return {ok:false,errors:[{field:'decisions',message:'decisions 객체가 필요합니다.'}]};
 for(const k of Object.keys(input))if(!ALLOWED_KEYS.has(k))err(k,'허용되지 않은 항목입니다.');
 for(const [k,allowed] of Object.entries(DECISION_ENUMS)){
  if(k==='selected_features')continue;
  if(!allowed.includes(input[k]))err(k,'허용되지 않은 값입니다.');
 }
 const f=input.selected_features;
 if(!Array.isArray(f)||f.length<1)err('selected_features','최소 한 가지 기능을 선택해 주세요.');
 else if(f.some(v=>!DECISION_ENUMS.selected_features.includes(v)))err('selected_features','허용되지 않은 기능 ID가 있습니다.');
 else if(new Set(f).size!==f.length)err('selected_features','중복된 기능 ID가 있습니다.');
 for(const k of BOOLEAN_KEYS)if(typeof input[k]!=='boolean')err(k,'true/false 값이 필요합니다.');
 for(const k of STRING_KEYS)if(typeof input[k]!=='string')err(k,'문자열이 필요합니다.');
 if(input.mock!==true)err('mock','Mock 기획 결과만 허용됩니다.');
 if(errors.length)return {ok:false,errors};

 // Required decisions and gates, in the same order as the UI steps.
 const name=input.project_name.trim(),notes=input.design_notes;
 if(!input.similar_reviewed)err('similar_reviewed','유사 앱 정보 제공 여부를 확인해 주세요.');
 if(input.similar_app_decision!=='new')err('similar_app_decision','신규 생성이 아닌 선택은 별도 흐름으로 분기해야 합니다.');
 if(input.design_choice==='custom')err('design_choice','디자인 변경 요청을 반영한 후 프리뷰 재확인이 필요합니다.');
 if(!input.preview_confirmed)err('preview_confirmed','전체 화면 프리뷰를 확인해 주세요.');
 if(notes.length>MAX_NOTES||CONTROL.test(notes))err('design_notes',`변경 요청은 ${MAX_NOTES}자 이하의 일반 텍스트여야 합니다.`);
 if(input.requested_scope==='undecided')err('requested_scope','조회 범위를 결정해야 합니다.');
 if(!name)err('project_name','프로젝트 이름을 입력해 주세요.');
 else if(name.length>MAX_NAME||/[\t\r\n]/.test(name)||CONTROL.test(name))err('project_name',`프로젝트 이름은 ${MAX_NAME}자 이하 한 줄이어야 합니다.`);
 if(!input.policy_confirmed)err('policy_confirmed','필수 보안 확인이 누락되었습니다.');
 if(!input.plan_review_confirmed)err('plan_review_confirmed','기획 내용 확인이 누락되었습니다.');
 if(errors.length)return {ok:false,errors};
 return {ok:true,decisions:{
  selected_features:[...f],similar_app_decision:input.similar_app_decision,similar_reviewed:true,preview_confirmed:true,
  design_choice:input.design_choice,design_notes:notes,data_kind:input.data_kind,
  file_usage:input.data_kind==='file'?input.file_usage:'planning_only',data_operation:input.data_operation,
  requested_scope:input.requested_scope,project_name:name,policy_confirmed:true,plan_review_confirmed:true,mock:true
 }};
}
