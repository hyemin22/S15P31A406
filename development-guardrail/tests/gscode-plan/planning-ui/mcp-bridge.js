import { App } from '@modelcontextprotocol/ext-apps';

const app = new App({name:'GSCode Planning',version:'0.5.0'});
let connected = false;
const status = document.createElement('p');
status.id = 'mcp-connection-status';
status.setAttribute('role','status');
status.style.cssText = 'font-size:13px;color:#50647d';
document.querySelector('.shell header')?.append(status);
function setStatus(message){status.textContent=message;}

// The original single-page app's state and validate() are declared in the preceding script.
// Access them through a deliberately small, explicit bridge rather than eval or unsafe DOM parsing.
window.__gscodeSubmit = async (payload) => {
  if (!connected) {setStatus('이 환경은 MCP Apps 연결을 지원하지 않습니다. 선택 결과 파일을 저장하세요.');return false;}
  try {
    const response = await app.callServerTool({name:'submit_planning_decisions',arguments:{decisions:payload}});
    if(response.isError) throw new Error(response.content?.[0]?.text || '제출 실패');
    const reply = JSON.parse(response.content?.[0]?.text ?? '{}');
    if(!reply.accepted) throw new Error(reply.reason||'제출이 거부되었습니다.');
    setStatus('선택 결과가 테스트용 MCP 서버에 전달되었습니다. 프로젝트는 생성되지 않았습니다.');
    await app.sendMessage({role:'user',content:[{type:'text',text:`GSCode Planning UI에서 선택한 사항을 제출했습니다. 아래 구조화된 데이터를 기획 초안에 반영하세요. 이는 Mock 데이터이며 실제 프로젝트 생성 승인으로 간주하지 마세요.\n${JSON.stringify(reply.decisions)}`} ]});
    return true;
  } catch(e) {setStatus(`전달 실패: ${String(e.message||e)}`);return false;}
};
app.onerror=(e)=>setStatus('MCP UI 오류: '+String(e));
try { await app.connect(); connected=true;setStatus('MCP Apps 연결됨 · 가상 기획 환경'); }
catch(e){setStatus('MCP Apps 호스트 연결 불가: '+String(e.message||e));}
