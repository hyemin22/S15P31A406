// 앱 주소의 플랫폼 머리말(ADR 0024). 배포 포털과 따로 빌드해 /_gscode/shell/ 아래에 둡니다(vite.app-shell.config.ts).
import './app-shell.css'

import { createApp } from 'vue'

import { XComponents } from '@/components/x'
import AppShell from './AppShell.vue'

createApp(AppShell).use(XComponents).mount('#app')
