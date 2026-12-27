<script setup lang="ts">
import { onActivated, onDeactivated, onMounted, onUnmounted, ref, watch } from 'vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MonitoringPage from '@/features/monitoring/MonitoringPanel.vue'
import ResponseAnalysis from '@/features/monitoring/ResponseAnalysis.vue'
import { useUserStore } from '@/store/modules/user'
import ServiceAvailability from './ServiceAvailability.vue'

defineOptions({ name: 'MonitoringDashboardPage' })

const responseSection = ref<HTMLElement>()
const userStore = useUserStore()
const showResponse = ref(false)
const route = useRoute()
let observer: IntersectionObserver | undefined
let frame = 0
let firstSnapshotPending = true
let anchorTop: number | undefined

// 只校准首次快照造成的位移，不重新聚焦。用户已主动离开时保留阅读位置。
function alignAfterSnapshot() {
  firstSnapshotPending = false
  const target = responseSection.value
  if (anchorTop == null || !target || document.activeElement !== target) { return }
  if (Math.abs(target.getBoundingClientRect().top - anchorTop) > 2) { return }
  // Element 表格在首帧量宽，下一帧才有真实行高；避免用骨架高度定位。
  frame = requestAnimationFrame(() => {
    frame = requestAnimationFrame(() => {
      if (target.isConnected && document.activeElement === target && route.hash === '#response-analysis') {
        target.scrollIntoView({ block: 'start' })
      }
    })
  })
}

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
    if (firstSnapshotPending) { anchorTop = target.getBoundingClientRect().top }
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
</script>

<template>
  <MonitoringPage class="monitoring-dashboard" @before-first-snapshot="alignAfterSnapshot">
    <template #response>
      <section id="response-analysis" ref="responseSection" class="response-section mrr-focus-surface" aria-label="接口响应分析" tabindex="-1">
        <ResponseAnalysis v-if="showResponse" :key="userStore.sessionEpoch" />
        <MrrSectionCard v-else title="接口响应分析" icon="i-lucide:gauge" description="最近 365 天 · 请求量、响应耗时与慢接口排行">
          <template #actions>
            <el-button @click="revealResponse">
              加载响应分析
            </el-button>
          </template>
          <span class="response-placeholder">最近 365 天 · 请求量、响应耗时与慢接口排行</span>
        </MrrSectionCard>
      </section>
    </template>

    <template #availability>
      <ServiceAvailability />
    </template>
  </MonitoringPage>
</template>

<style scoped>
.response-placeholder {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.response-section {
  min-width: 0;
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-page-gap));
}
</style>
