<script setup lang="ts">
import type { ExampleId } from '../catalog'
import { nextTick, ref } from 'vue'

defineProps<{ example: ExampleId }>()

const state = ref('loaded')
const NavSearch = defineAsyncComponent(() => import('@/layouts/components/Topbar/Toolbar/NavSearch/search.vue'))
const searchOpen = ref(false)
const searchMounted = ref(false)
const searchTrigger = ref<{ $el: HTMLButtonElement }>()

function openSearchPreview() {
  searchMounted.value = true
  searchOpen.value = true
}

const modalOpen = ref(false)
const drawerOpen = ref(false)
const message = ref('选择一个浮层查看实际效果。')
const glassBlur = ref(true)
const popover = ref<{ hide: () => void }>()
const popoverPosition = {
  modifiers: [
    { name: 'flip', options: { fallbackPlacements: ['top-start'], flipVariations: false } },
    { name: 'preventOverflow', options: { padding: 12, tether: false } },
  ],
}
const modalTrigger = ref<{ $el: HTMLButtonElement }>()
const drawerTrigger = ref<{ $el: HTMLButtonElement }>()

// Only restore focus after the actual close lifecycle. A newly opened overlay
// owns focus; an earlier close must not pull focus out of it.
async function restoreFocus(kind: 'modal' | 'drawer' | 'search') {
  await nextTick()
  if (modalOpen.value || drawerOpen.value || searchOpen.value) { return }
  const trigger = { modal: modalTrigger, drawer: drawerTrigger, search: searchTrigger }[kind].value
  if (trigger?.$el.isConnected) { trigger.$el.focus() }
}

function confirm(kind: string) {
  modalOpen.value = false
  drawerOpen.value = false
  message.value = `${kind}示例已确认。`
}
</script>

<template>
  <div v-if="example === 'feedback'" class="example-stack">
    <el-segmented v-model="state" aria-label="内容示例状态" size="small" :options="[{ label: '正常', value: 'loaded' }, { label: '加载中', value: 'loading' }, { label: '无数据', value: 'empty' }, { label: '加载失败', value: 'error' }]" />
    <AppLoading v-if="state === 'loading'" :rows="3" :cols="3" />
    <AppEmpty v-else-if="state === 'empty'" description="还没有演示项目，可以恢复示例内容。" action-text="恢复示例" @action="state = 'loaded'" />
    <AppError v-else-if="state === 'error'" message="演示加载失败，点击重试恢复正常状态。" @retry="state = 'loaded'" />
    <div v-else class="example-stack">
      <el-alert title="示例内容已就绪" description="此提示用于检查成功状态和说明层级。" type="success" show-icon :closable="false" />
      <p class="example-note">
        进度示例 64%
      </p>
      <el-progress :percentage="64" :stroke-width="16" :show-text="false" class="mrr-compact-progress" aria-label="演示任务进度 64%" />
    </div>
  </div>
  <div v-else-if="example === 'overlays'" class="example-stack">
    <div class="example-row">
      <el-button ref="modalTrigger" class="mrr-button-flow" :auto-insert-space="false" @click="modalOpen = true">
        打开对话框
      </el-button>
      <el-button ref="drawerTrigger" class="mrr-button-flow" :auto-insert-space="false" @click="drawerOpen = true">
        打开抽屉
      </el-button>
      <el-button ref="searchTrigger" class="mrr-button-flow" :auto-insert-space="false" @click="openSearchPreview">
        预览导航搜索
      </el-button>
      <NavSearch v-if="searchMounted" v-model="searchOpen" preview @closed="restoreFocus('search')" @preview-select="message = `已预览「${$event}」，未跳转页面。`" />
      <el-popover ref="popover" role="dialog" trigger="click" placement="bottom-start" :popper-options="popoverPosition" :offset="4" :show-arrow="false" width="max-content" popper-class="mrr-light-popover">
        <template #reference>
          <el-button class="mrr-button-flow" :auto-insert-space="false" @keydown.esc="popover?.hide()">
            打开气泡
          </el-button>
        </template>
        <p>气泡用于补充轻量说明，点击外部或按 Escape 关闭。</p>
      </el-popover>
    </div>
    <p class="example-note" role="status">
      {{ message }}
    </p>
    <MrrDialog v-model="modalOpen" title="对话框示例" description="预览标题、内容、操作与焦点。" show-cancel-button class="gallery-demo-dialog" @closed="restoreFocus('modal')" @confirm="confirm('对话框')">
      <p>这是一个真实的对话框组件。可以确认、取消，或按 Escape 关闭。</p>
    </MrrDialog>
    <MrrDrawer v-model="drawerOpen" title="抽屉示例" description="查看侧边详情与底部操作。" show-cancel-button content-class="gallery-demo-drawer" @closed="restoreFocus('drawer')" @confirm="confirm('抽屉')">
      <p>这是合成的详情内容，用于验收抽屉的阅读和关闭体验。</p>
    </MrrDrawer>
  </div>
  <div v-else class="example-stack">
    <p class="example-note">
      毛玻璃（backdrop-filter）与背景模糊已在生产 UI 整体下线：外观设置面板、导航搜索、侧栏菜单、登录页等浮层一律使用不透明表面。
      以下演示仅在本页启用，用于比较效果与将来启用时的验收。
    </p>
    <div class="glass-demo-stage">
      <div class="glass-demo-backdrop" aria-hidden="true">
        <span v-for="index in 5" :key="index" :class="`glass-demo-blob glass-demo-blob--${index}`" />
        <span class="glass-demo-grid" />
      </div>
      <div class="glass-demo-panel" :class="glassBlur ? 'glass-demo-panel--frosted' : 'glass-demo-panel--opaque'">
        <p class="glass-demo-title">
          毛玻璃浮层
        </p>
        <p class="glass-demo-text">
          {{ glassBlur ? 'backdrop-filter: blur(20px) saturate(145%)，半透明底色。' : '不透明表面（生产 UI 当前形态）。' }}
        </p>
      </div>
    </div>
    <div class="example-row">
      <el-switch :id="`${example}-glass-switch`" v-model="glassBlur" />
      <label :for="`${example}-glass-switch`">启用毛玻璃（关闭则对比生产 UI 的不透明表面）</label>
    </div>
  </div>
</template>

<style scoped>
/*
 * 毛玻璃演示专区：backdrop-filter 只允许出现在这里，
 * 生产 UI 的浮层表面（glass-surface.css 等）一律不透明。
 */
.glass-demo-stage {
  position: relative;
  min-height: 220px;
  overflow: hidden;
  border-radius: var(--mrr-radius-lg);
}

.glass-demo-backdrop {
  position: absolute;
  inset: 0;
  overflow: hidden;
  background: var(--mrr-card);
}

.glass-demo-blob {
  position: absolute;
  display: block;
  width: 150px;
  height: 150px;
  border-radius: 50%;
  opacity: 0.85;
  filter: blur(6px);
}

.glass-demo-blob--1 { top: -30px; left: -20px; background: #60a5fa; }
.glass-demo-blob--2 { top: 60px; left: 34%; background: #34d399; }
.glass-demo-blob--3 { top: -20px; right: 26%; background: #f472b6; }
.glass-demo-blob--4 { bottom: -40px; left: 14%; background: #fbbf24; }
.glass-demo-blob--5 { right: -30px; bottom: -50px; background: #a78bfa; }

.glass-demo-grid {
  position: absolute;
  inset: 12px;
  background-image:
    linear-gradient(rgb(15 23 42 / 16%) 1px, transparent 1px),
    linear-gradient(90deg, rgb(15 23 42 / 16%) 1px, transparent 1px);
  background-size: 28px 28px;
}

.glass-demo-panel {
  position: relative;
  max-width: 420px;
  padding: var(--mrr-space-5) var(--mrr-space-6);
  margin: var(--mrr-space-6) auto;
  border-radius: var(--mrr-radius-xl);
}

.glass-demo-panel--frosted {
  background: rgb(255 255 255 / 55%);
  border: 1px solid rgb(255 255 255 / 65%);
  box-shadow: var(--mrr-shadow-lg);
  backdrop-filter: blur(20px) saturate(145%);
}

:root.dark .glass-demo-panel--frosted {
  background: rgb(23 30 42 / 55%);
  border-color: rgb(255 255 255 / 14%);
}

.glass-demo-panel--opaque {
  background: var(--mrr-popover);
  border: 1px solid var(--mrr-border);
  box-shadow: var(--mrr-shadow-lg);
}

.glass-demo-title {
  margin: 0 0 var(--mrr-space-1);
  font-size: 15px;
  font-weight: 700;
}

.glass-demo-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
}
</style>
