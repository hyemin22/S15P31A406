import './assets/main.css'

import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import router from './router'
import { XComponents } from './components/x'
import { getSession } from './auth/session'

const app = createApp(App)

app.use(createPinia())
app.use(router)
app.use(XComponents)

app.mount('#app')

if (getSession().loginRequired) getSession().watchLogout()
