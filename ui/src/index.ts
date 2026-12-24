import { definePlugin } from '@halo-dev/ui-shared'
import { markRaw } from 'vue'
import ClawBotMenuIcon from '@/components/ClawBotMenuIcon.vue'

export default definePlugin({
  components: {},
  routes: [
    {
      parentName: 'Root',
      route: {
        path: '/clawbot/setup',
        name: 'ClawBotSetup',
        component: () => import('./views/SetupView.vue'),
        meta: { title: 'ClawBot 环境设置', permissions: ['*'], searchable: true, hideFooter: true },
      },
    },
    {
      parentName: 'Root',
      route: {
        path: '/clawbot/records',
        name: 'ClawBotRecords',
        component: () => import('./views/RecordsView.vue'),
        meta: { title: 'ClawBot 记录', permissions: ['*'], searchable: true, hideFooter: true },
      },
    },
    {
      parentName: 'Root',
      route: {
        path: '/clawbot/customer-service',
        name: 'ClawBotCustomerService',
        component: () => import('./views/CustomerServiceView.vue'),
        meta: { title: 'ClawBot 在线客服', permissions: ['*'], searchable: true, hideFooter: true },
      },
    },
    {
      parentName: 'Root',
      route: {
        path: '/clawbot/commands',
        redirect: (to) => ({ path: '/clawbot/records', query: to.query }),
      },
    },
    {
      parentName: 'Root',
      route: {
        path: '/clawbot',
        name: 'ClawBotConnection',
        component: () => import('./views/ConnectionView.vue'),
        meta: {
          title: '微信 ClawBot',
          hideFooter: true,
          permissions: ['*'],
          searchable: true,
          menu: {
            name: '微信 ClawBot',
            group: 'tool',
            icon: markRaw(ClawBotMenuIcon),
            priority: 0,
          },
        },
      },
    },
  ],
  extensionPoints: {},
})
