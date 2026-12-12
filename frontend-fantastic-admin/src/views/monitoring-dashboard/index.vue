<script setup lang="ts">
import { onActivated, onDeactivated, onMounted, onUnmounted, ref, watch } from 'vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MonitoringPage from '@/views/monitoring/index.vue'
import ResponseAnalysis from '@/views/response-analysis/index.vue'

defineOptions({ name: 'MonitoringDashboardPage' })

const responseSection = ref<HTMLElement>()
const showResponse = ref(false)
const route = useRoute()
let observer: IntersectionObserver | undefined
let frame = 0

function revealResponse() {
  showResponse.value = true
  observer?.disconnect()
}

function followAnchor() {
  window.removeEventListener('mrr:app-ready', followAnchor)
  cancelAnimationFrame(frame)
  if (route.path !== '/monitoring' || route.hash !== '#response-analysis') { return }
  revealResponse()
  // 首次直达时启动遮罩仍让主应用 visibility:hidden，浏览器会忽略 focus。
  if (document.documentElement.dataset.mrrStartup === 'pending') {
    window.addEventListener('mrr:app-ready', followAnchor, { once: true })
    return
  }
  frame = requestAnimationFrame(() => {
    const target = responseSection.value
    if (!target?.isConnected) { return }
    target.focus({ preventScroll: true })
    target.scrollIntoView({ block: 'start' })
  })
}

function activate() {
  followAnchor()
  if (showResponse.value || !responseSection.value) { return }
  if (typeof IntersectionObserver === 'undefined') {
    revealResponse()
    return
  }
  observer ??= new IntersectionObserver((entries) => {
    if (entries.some(entry => entry.isIntersecting) && responseSection.value?.isConnected) {
      revealResponse()
    }
  }, { rootMargin: '160px 0px' })
  observer.observe(responseSection.value)
}

function suspend() {
  window.removeEventListener('mrr:app-ready', followAnchor)
  cancelAnimationFrame(frame)
  observer?.disconnect()
}

watch(() => route.fullPath, followAnchor, { flush: 'post' })
onMounted(activate)
onActivated(activate)
onDeactivated(suspend)
onUnmounted(suspend)

const router = useRouter()
const statusHref = router.resolve({ name: 'publicStatus' }).href
const statusFrameKey = ref(0)

function reloadStatusFrame() {
  statusFrameKey.value += 1
}

function openStatusPage() {
  window.open(statusHref, '_blank', 'noopener,noreferrer')
}
</script>

<template>
  <MonitoringPage class="monitoring-dashboard">
    <template #response>
      <section id="response-analysis" ref="responseSection" class="response-section mrr-focus-surface" aria-label="接口响应分析" tabindex="-1">
        <ResponseAnalysis v-if="showResponse" />
        <MrrSectionCard v-else title="接口响应分析" icon="i-lucide:gauge" description="最近 365 天 · 请求量、响应耗时与慢接口排行">
          <el-button @click="revealResponse">
            加载响应分析
          </el-button>
        </MrrSectionCard>
      </section>
    </template>

    <section class="embedded-status-section">
      <!-- 自写卡头 → MrrSectionCard：标题 14px / 650、操作在右，与上方监控页各分区卡同一外观。 -->
      <MrrSectionCard
        class="embedded-status-card"
        title="服务可用性状态"
        description="嵌入公开状态页，查看最近 90 天可用率、每日状态和异常区间"
        icon="i-lucide:activity"
        body-padding="none"
      >
        <template #actions>
          <el-button @click="reloadStatusFrame">
            重新加载
          </el-button>
          <el-button type="primary" plain @click="openStatusPage">
            独立打开
          </el-button>
        </template>

        <iframe
          :key="statusFrameKey"
          class="embedded-status-frame"
          :src="statusHref"
          title="MRR 服务可用性状态"
          loading="lazy"
        />
      </MrrSectionCard>
    </section>
  </MonitoringPage>
</template>

<style scoped>
.response-section {
  min-width: 0;
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-page-gap));
}

.embedded-status-card {
  overflow: hidden;
  border-radius: var(--mrr-radius-card);
}

.embedded-status-frame {
  display: block;
  width: 100%;
  height: min(1080px, calc(100vh - 150px));
  min-height: 720px;
  background: var(--el-bg-color-page);
  border: 0;
}

@media (max-width: 760px) {
  .embedded-status-frame {
    height: 820px;
    min-height: 640px;
  }
}
</style>
