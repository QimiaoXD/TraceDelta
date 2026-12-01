import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '../stores/auth'

const MainLayout = () => import('../layouts/MainLayout.vue')
const LoginView = () => import('../views/LoginView.vue')
const DatasetsView = () => import('../views/DatasetsView.vue')
const DatasetDetailView = () => import('../views/DatasetDetailView.vue')
const ProvidersView = () => import('../views/ProvidersView.vue')
const HttpTargetsView = () => import('../views/HttpTargetsView.vue')
const RunsView = () => import('../views/RunsView.vue')
const RunDetailView = () => import('../views/RunDetailView.vue')
const TraceDetailView = () => import('../views/TraceDetailView.vue')
const DiffsView = () => import('../views/DiffsView.vue')
const DiffDetailView = () => import('../views/DiffDetailView.vue')
const GatesView = () => import('../views/GatesView.vue')
const RagCorporaView = () => import('../views/RagCorporaView.vue')

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: LoginView,
    },
    {
      path: '/',
      component: MainLayout,
      redirect: '/datasets',
      children: [
        {
          path: 'datasets',
          name: 'datasets',
          component: DatasetsView,
        },
        {
          path: 'datasets/:id',
          name: 'dataset-detail',
          component: DatasetDetailView,
        },
        {
          path: 'providers',
          name: 'providers',
          component: ProvidersView,
        },
        {
          path: 'http-targets',
          name: 'http-targets',
          component: HttpTargetsView,
        },
        {
          path: 'runs',
          name: 'runs',
          component: RunsView,
        },
        {
          path: 'runs/:id',
          name: 'run-detail',
          component: RunDetailView,
        },
        {
          path: 'traces/:traceId',
          name: 'trace-detail',
          component: TraceDetailView,
        },
        {
          path: 'diffs',
          name: 'diffs',
          component: DiffsView,
        },
        {
          path: 'diffs/:id',
          name: 'diff-detail',
          component: DiffDetailView,
        },
        {
          path: 'rag-corpora',
          name: 'rag-corpora',
          component: RagCorporaView,
        },
        {
          path: 'gates',
          name: 'gates',
          component: GatesView,
        },
      ],
    },
  ],
})

router.beforeEach((to) => {
  const auth = useAuthStore()
  if (to.path !== '/login' && !auth.isLoggedIn) {
    return '/login'
  }
  if (to.path === '/login' && auth.isLoggedIn) {
    return '/datasets'
  }
  return true
})

export default router
