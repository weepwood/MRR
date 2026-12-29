import { ElButton } from 'element-plus'
import { createPinia } from 'pinia'
import { createApp, h, ref } from 'vue'
import MrrScanContentDialog from '../../src/components/MrrScanContentDialog/index.vue'
import ClassificationReview from '../../src/features/archive/ocr/ClassificationReview.vue'
import OcrPanel from '../../src/features/archive/ocr/OcrPanel.vue'
import { useUserStore } from '../../src/store/modules/user'
import { focusOverlayTrigger } from '../../src/ui/provider/overlay-trigger'
import { applyThemePalette } from '../../src/utils/theme-palette'
import '@unocss/reset/tailwind-compat.css'
import 'virtual:uno.css'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import '../../src/assets/styles/globals.css'
import '../../src/assets/styles/motion.css'

const params = new URLSearchParams(location.search)
const scheme = params.get('scheme') === 'dark' ? 'dark' : 'light'
document.documentElement.classList.toggle('dark', scheme === 'dark')
applyThemePalette(document.documentElement, params.get('palette'), scheme)
document.documentElement.dataset.motion = 'on'

const pinia = createPinia()
const user = useUserStore(pinia)
// Synthetic fixture only; production authorization and API are not altered.
user.setSession({ token: 'synthetic-overlay-test', user: { username: 'synthetic', roleCode: 'ADMIN', permissions: [] } })

createApp({
  setup() {
    const scan = ref<number | null>(null)
    const closeCount = ref(0)
    const reviewJob = ref('synthetic-job-a')
    window.addEventListener('mrr-test-revoke', () => { user.sessionStatus = 'anonymous' })
    window.addEventListener('mrr-test-replace-token', () => {
      const token = 'synthetic-new-session'
      if (user.token === token) { return }
      user.setSession({ token, user: { username: 'synthetic-replacement', roleCode: 'ADMIN', permissions: [] } })
    })
    window.addEventListener('mrr-test-replace-session', () => {
      user.setSession({ token: user.token, user: { username: 'synthetic-replacement', roleCode: 'ADMIN', permissions: [] } })
    })
    return () => h('main', { style: 'display:grid;gap:16px;padding:24px;max-width:600px' }, [
      h(ElButton, { onClick: (event: MouseEvent) => { focusOverlayTrigger(event); scan.value = 11 } }, () => '打开影像核对'),
      h('output', { 'data-testid': 'scan-close-count' }, String(closeCount.value)),
      scan.value !== null ? h(MrrScanContentDialog, { scanId: scan.value, onClose: () => { scan.value = null; closeCount.value++ } }) : null,
      h(OcrPanel, { scanId: 11, expectedArchiveId: 1, unclassified: true }),
      ...(params.get('classification') === '1'
        ? [
            h(ElButton, { onClick: () => { reviewJob.value = 'synthetic-job-b' } }, () => '切换审核任务'),
            h(ClassificationReview, { jobId: reviewJob.value }),
          ]
        : []),
    ])
  },
}).use(pinia).mount('#app')
