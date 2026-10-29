import { createApp } from 'vue'
import './selection.css'
import { XComponents } from '@/components/x'
import SelectionApp from './SelectionApp.vue'

createApp(SelectionApp).use(XComponents).mount('#app')
