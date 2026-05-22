import { createRouter, createWebHistory } from 'vue-router'

const routes = [
  {
    path: '/',
    name: 'Home',
    component: () => import('@/features/home/HomeView.vue'),
    meta: { title: 'AI 智能助手' }
  },
  {
    path: '/xinqing',
    name: 'XinQingAssistant',
    component: () => import('@/features/xinqing/XinQingView.vue'),
    meta: { title: '心晴助手' }
  },
  {
    path: '/super-agent',
    name: 'SuperAgent',
    component: () => import('@/features/super-agent/SuperAgentView.vue'),
    meta: { title: 'AI 超级智能体' }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.beforeEach((to, from, next) => {
  if (to.meta.title) document.title = to.meta.title
  next()
})

export default router
