// Local-browser bridge for planning-ui/index.html, served only by mock/planning-local-server.mjs (in mock/planning-daemon.mjs).
// Replaces mcp-bridge.js there: submits the same decisions payload to the loopback server instead of an MCP Apps host.
(function(){
  'use strict';
  const sessionId = (location.pathname.match(/^\/s\/(ps_[0-9a-f]{32})\/$/) || [])[1];
  const storageKey = 'gscode-planning-token:' + sessionId;
  const status = document.createElement('p');
  status.id = 'local-connection-status';
  status.setAttribute('role','status');
  status.style.cssText = 'font-size:13px;color:#50647d';
  document.querySelector('.shell header')?.append(status);
  function setStatus(message){status.textContent=message;}

  // The token arrives in the URL fragment (never sent to the server or in Referer), then is removed from the address bar.
  // sessionStorage keeps it for a reload of this tab only.
  let token = '';
  const fromHash = new URLSearchParams(location.hash.slice(1)).get('token') || '';
  if (/^[A-Za-z0-9_-]{43}$/.test(fromHash)) {
    token = fromHash;
    try { sessionStorage.setItem(storageKey, token); } catch {}
  } else {
    try { token = sessionStorage.getItem(storageKey) || ''; } catch {}
  }
  if (location.hash) history.replaceState(null, '', location.pathname);

  function api(action, init){
    return fetch(`/api/sessions/${sessionId}/${action}`, {
      ...init, credentials:'omit', cache:'no-store', referrerPolicy:'no-referrer',
      headers:{...(init && init.headers), Authorization:'Bearer ' + token},
    });
  }
  function markSubmitted(){
    const button = document.getElementById('submitMcp');
    if (button) { button.disabled = true; button.textContent = '제출 완료'; }
    setStatus("선택 결과가 저장되었습니다. 채팅으로 돌아가 '선택 완료'라고 입력하세요. 프로젝트는 생성되지 않았습니다.");
  }

  if (!sessionId || !token) {
    setStatus('세션 토큰이 없습니다. AI가 알려준 전체 링크로 다시 열어 주세요. (제출 불가)');
  } else {
    setStatus('로컬 기획 세션에 연결됨 · 가상 기획 환경');
    api('status').then(async r => {
      if (r.status === 401 || r.status === 404) { setStatus('세션이 만료되었거나 링크가 올바르지 않습니다. AI에게 기획 화면을 다시 열어 달라고 요청하세요.'); return; }
      const body = await r.json();
      if (body.status === 'completed') markSubmitted();
    }).catch(() => setStatus('로컬 기획 서버에 연결할 수 없습니다. 서버가 종료되었을 수 있으니 AI에게 기획 화면을 다시 열어 달라고 요청하세요.'));
  }

  // Called by the existing UI's submit button after its own validate() passes; the server validates again.
  window.__gscodeSubmit = async (payload) => {
    if (!sessionId || !token) { setStatus('세션 토큰이 없어 제출할 수 없습니다. JSON 저장을 사용하세요.'); return false; }
    try {
      const r = await api('submit', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({decisions:payload})});
      const body = await r.json().catch(() => ({}));
      if (r.ok && body.accepted) { markSubmitted(); return true; }
      if (r.status === 409) { markSubmitted(); setStatus('이미 제출된 세션입니다. 처음 제출한 결과가 유지됩니다.'); return false; }
      const detail = Array.isArray(body.errors) ? body.errors.map(e => e.message).join(' ') : '';
      setStatus(`제출 실패: ${(body.error && body.error.message) || r.status} ${detail}`.trim());
      return false;
    } catch (e) { setStatus('제출 실패: 로컬 기획 서버에 연결할 수 없습니다.'); return false; }
  };
})();
