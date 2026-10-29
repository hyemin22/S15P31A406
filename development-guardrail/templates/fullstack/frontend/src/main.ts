import './assets/main.css'

import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import { installClientErrorReporting } from './lib/clientErrors'
import router from './router'
import { XComponents } from './components/x'

const app = createApp(App)

// 처리되지 않은 화면 오류를 백엔드로 보내 운영 관리 오류 탭에서 봅니다(가드레일 규칙 G-12).
installClientErrorReporting(app)

app.use(createPinia())
app.use(router)
app.use(XComponents)

app.mount('#app')
