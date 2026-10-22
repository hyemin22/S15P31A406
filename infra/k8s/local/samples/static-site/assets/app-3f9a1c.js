// 로컬 E2E 확인용. SPA 경로(예: /reports/2024)로 들어와도 index.html이 열리는지 화면에 경로를 보여 줍니다.
document.getElementById('route').textContent = `경로: ${location.pathname}`
