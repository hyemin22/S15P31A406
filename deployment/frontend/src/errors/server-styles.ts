// 정적 오류 화면(scripts/build-error-pages.mjs)의 스타일 빌드 진입점입니다.
// 토큰·기본 스타일·폰트(server.css) 다음에 화면이 쓰는 x- 컴포넌트(x-button, x-icon)의 스타일을 싣습니다.
// 화면 HTML은 render.ts가 따로 만들므로 이 파일의 스크립트 결과는 쓰지 않습니다.
import './server.css'
import '@/components/x/XButton.vue'
import '@/components/x/XIcon.vue'
