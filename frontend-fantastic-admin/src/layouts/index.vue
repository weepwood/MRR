<script setup lang="ts">
import { ElFocusTrap } from 'element-plus/es/components/focus-trap/index'
import { useSlots } from '@/slots'
import eventBus from '@/utils/eventBus'

import Header from './components/Header/index.vue'
import MainSidebar from './components/MainSidebar/index.vue'
import SubSidebar from './components/SubSidebar/index.vue'
import Topbar from './components/Topbar/index.vue'

defineOptions({
  name: 'Layout',
})

const HotkeysIntro = defineAsyncComponent(() => import('./components/HotkeysIntro/index.vue'))
const LinkView = defineAsyncComponent(() => import('./components/views/link.vue'))

const routeInfo = useRoute()
const settingsStore = useSettingsStore()
const keepAliveStore = useKeepAliveStore()
const userStore = useUserStore()
const menuStore = useMenuStore()
const hotkeysIntroVisible = ref(false)

// 头部是否隐藏
const isHeaderHide = computed(() => {
  return ['single', 'side'].includes(settingsStore.settings.menu.mode) || settingsStore.mode === 'mobile'
})

// 侧边栏主导航是否隐藏
const isMainSidebarHide = computed(() => {
  return settingsStore.settings.menu.mode === 'single'
    || (settingsStore.settings.menu.mode === 'head' && settingsStore.mode !== 'mobile')
})

// 侧边栏次导航是否隐藏
const isSubSidebarHide = computed(() => {
  return menuStore.sidebarMenus.every(item => item.meta?.menu === false)
})

// 标签栏是否隐藏
const isTabbarHide = computed(() => {
  return !settingsStore.settings.tabbar.enable
})

// 工具栏是否隐藏
const isToolbarHide = computed(() => {
  return !settingsStore.settings.toolbar.enable
    || !Object.keys(settingsStore.settings.toolbar).some((key) => {
      if (settingsStore.settings.app.routeBaseOn === 'filesystem' && key === 'breadcrumb') {
        return false
      }
      return settingsStore.settings.toolbar[key as keyof typeof settingsStore.settings.toolbar]
    })
})

const mainContent = useTemplateRef('mainContent')
const sidebar = useTemplateRef('sidebar')
const isMobileSidebarOpen = computed(() => settingsStore.mode === 'mobile' && !settingsStore.settings.menu.subMenuCollapse)

function restoreSidebarFocus() {
  document.getElementById('mrr-mobile-sidebar-toggle')?.focus({ preventScroll: true })
}

function closeMobileSidebar(event: Event) {
  if (isMobileSidebarOpen.value) {
    event.stopPropagation()
    settingsStore.toggleSidebarCollapse()
    restoreSidebarFocus()
  }
}

watch(isMobileSidebarOpen, (open, _, onCleanup) => {
  // 只释放本抽屉添加的锁；切换到桌面和卸载布局时也会清理。
  if (open && !document.body.classList.contains('overflow-hidden')) {
    document.body.classList.add('overflow-hidden')
    onCleanup(() => document.body.classList.remove('overflow-hidden'))
  }
  if (open) {
    // 统一处理指针和键盘打开。等侧栏可见再移动焦点，避免快速关闭后抢回焦点。
    void nextTick(() => {
      const drawer = sidebar.value
      if (!drawer || !isMobileSidebarOpen.value) { return }
      drawer.querySelector<HTMLElement>('.mrr-navigation-control')?.focus()
      if (!drawer.contains(document.activeElement)) { drawer.focus() }
    })
  }
  else if (settingsStore.mode === 'mobile' && sidebar.value?.contains(document.activeElement)) {
    restoreSidebarFocus()
  }
}, { immediate: true })

// 断点切换会卸载顶部导航或收起侧栏。只有原来在导航内的焦点需要交接。
watch(() => settingsStore.mode, async (mode) => {
  const active = document.activeElement
  if (!active?.closest('#mrr-sidebar, #mrr-mobile-sidebar-toggle, #app-main .header-container')) { return }
  await nextTick()
  if (mode !== settingsStore.mode || (active !== document.activeElement && document.activeElement !== document.body)) { return }

  if (mode === 'mobile') {
    restoreSidebarFocus()
    return
  }
  const target = settingsStore.settings.menu.mode === 'head'
    ? document.querySelector('#app-main .header-container')
    : sidebar.value
  if (target && !target.contains(active)) {
    const control = target.querySelector<HTMLElement>('.mrr-navigation-control[aria-pressed="true"]')
      ?? target.querySelector<HTMLElement>('.mrr-navigation-control')
    control?.focus({ preventScroll: true })
  }
})

const isLink = computed(() => !!routeInfo.meta.link)

function toggleHotkeysIntro() {
  hotkeysIntroVisible.value = !hotkeysIntroVisible.value
}

watch(() => routeInfo.path, () => {
  if (settingsStore.mode === 'mobile') {
    settingsStore.$patch((state) => {
      state.settings.menu.subMenuCollapse = true
    })
  }
})

onMounted(() => {
  eventBus.on('global-hotkeys-intro-toggle', toggleHotkeysIntro)
  // 运行错误中心角标轮询：有 system:error:read 权限的会话才开始拉取。
  useRuntimeErrorsBadgeStore().start()
})

onBeforeUnmount(() => {
  eventBus.off('global-hotkeys-intro-toggle', toggleHotkeysIntro)
  useRuntimeErrorsBadgeStore().stop()
})
</script>

<template>
  <div
    class="layout" :style="{
      '--g-header-actual-height': isHeaderHide ? '0px' : 'var(--g-header-height)',
      '--g-main-sidebar-actual-width': isMainSidebarHide ? '0px' : 'var(--g-main-sidebar-width)',
      '--g-sub-sidebar-actual-width': isSubSidebarHide ? '0px' : (settingsStore.settings.menu.subMenuCollapse && settingsStore.mode !== 'mobile' ? 'var(--g-sub-sidebar-collapse-width)' : 'var(--g-sub-sidebar-width)'),
      '--g-tabbar-actual-height': isTabbarHide ? '0px' : 'var(--g-tabbar-height)',
      '--g-toolbar-actual-height': isToolbarHide ? '0px' : 'var(--g-toolbar-height)',
    }"
  >
    <!-- macOS 的 WebKit 可跳过默认链接，显式保留键盘入口的文档顺序。 -->
    <a class="skip-to-content" tabindex="0" href="#mrr-main-content" @click.prevent="mainContent?.focus()">
      跳至主内容
    </a>
    <div id="app-main">
      <Header />
      <div class="wrapper">
        <!-- 只在移动抽屉展开时循环 Tab，桌面导航仍按文档顺序离开。 -->
        <ElFocusTrap :loop="isMobileSidebarOpen" :focus-trap-el="sidebar ?? undefined">
          <div id="mrr-sidebar" ref="sidebar" class="sidebar-container" :class="{ show: isMobileSidebarOpen }" :tabindex="isMobileSidebarOpen ? -1 : undefined" @keydown.esc="closeMobileSidebar">
            <MainSidebar />
            <SubSidebar />
          </div>
        </ElFocusTrap>
        <!-- 遮罩与抽屉同节奏进出：visibility 延迟到淡出结束再隐藏，关闭时不再「啪」地消失。 -->
        <button type="button" aria-label="关闭侧栏导航" tabindex="-1" class="mobile-sidebar-mask" :class="{ 'is-visible': isMobileSidebarOpen }" @click="closeMobileSidebar" />
        <div class="main-container pb-[var(--g-main-container-padding-bottom)]">
          <Topbar />
          <main id="mrr-main-content" ref="mainContent" class="main mrr-focus-surface" tabindex="-1">
            <RouterView v-if="userStore.isSessionVerified" :key="userStore.sessionEpoch" v-slot="{ Component, route }">
              <!-- 主内容不使用离场过渡，避免新旧页面在重页面切换时叠加闪烁。 -->
              <KeepAlive :include="keepAliveStore.list" :max="10">
                <component :is="Component" v-show="!isLink" :key="route.name ?? route.path" />
              </KeepAlive>
            </RouterView>
            <LinkView v-if="userStore.isSessionVerified && isLink" />
          </main>
          <FaCopyright />
        </div>
      </div>
    </div>
    <HotkeysIntro v-if="hotkeysIntroVisible" v-model="hotkeysIntroVisible" />
    <component :is="useSlots('free-position')" />
  </div>
</template>

<style scoped>
[data-mode="mobile"] {
  /* 选择器带到 .wrapper，是为了让这里的声明压过下面 .wrapper .sidebar-container 的同优先级简写。 */
  .wrapper .sidebar-container {
    visibility: hidden;
    transform: translateX(calc((var(--g-main-sidebar-width) + var(--g-sub-sidebar-width)) * -1));

    /* Only the mobile drawer needs delayed visibility when closing.
     * Desktop must not inherit a visibility delay when the startup shell is removed. */
    transition:
      width var(--mrr-motion-move) var(--mrr-ease-switch),
      top var(--mrr-motion-move) var(--mrr-ease-out),
      transform var(--mrr-motion-overlay) var(--mrr-ease-switch),
      box-shadow var(--mrr-motion-overlay) var(--mrr-ease-out),
      visibility 0s linear var(--mrr-motion-overlay);

    &.show {
      visibility: visible;
      box-shadow: 20px 0 48px rgb(15 23 42 / 18%);
      transform: translateX(0);

      /* 展开方向不等延迟：延迟只留给收起，让滑出动画在隐藏前播完。 */
      transition-delay: 0s;
    }
  }

  .main-container {
    margin-left: 0 !important;
  }

  &[data-menu-mode="single"] {
    .sidebar-container {
      transform: translateX(calc(var(--g-sub-sidebar-width) * -1));

      &.show {
        transform: translateX(0);
      }
    }
  }
}

.layout {
  min-height: 100%;
  background: var(--mrr-app-shell-bg);
}

.skip-to-content {
  position: fixed;
  top: var(--mrr-space-2);
  left: var(--mrr-space-2);
  z-index: var(--mrr-z-header);
  padding: var(--mrr-space-2) var(--mrr-space-4);
  color: var(--mrr-primary-foreground);
  background: var(--mrr-primary);
  border-radius: var(--mrr-radius-md);
  transform: translateY(calc(-100% - var(--mrr-space-4)));

  &:focus {
    outline: 2px solid var(--mrr-ring);
    outline-offset: 2px;
    transform: none;
  }
}

#app-main {
  width: 100%;
  min-height: 100%;
  margin: 0 auto;
}

.wrapper {
  position: relative;
  width: 100%;
  min-height: 100%;
  padding-top: var(--g-header-actual-height);
  transition: padding-top var(--mrr-motion-move) var(--mrr-ease-out);

  .sidebar-container {
    position: fixed;
    top: var(--g-header-actual-height);
    bottom: 0;
    z-index: var(--mrr-z-sidebar);
    display: flex;
    width: calc(var(--g-main-sidebar-actual-width) + var(--g-sub-sidebar-actual-width));
    overflow: hidden;
    background: var(--mrr-navigation-bg);
    border-right: 1px solid var(--mrr-navigation-border);

    /*
     * 桌面端收起/展开属于「展开收起」，走 move 档；移动端抽屉属于浮层，走 overlay 档。
     * visibility 的延迟仅用于上方移动端抽屉，不参与桌面首屏揭示。
     */
    transition:
      width var(--mrr-motion-move) var(--mrr-ease-switch),
      top var(--mrr-motion-move) var(--mrr-ease-out),
      transform var(--mrr-motion-overlay) var(--mrr-ease-switch),
      box-shadow var(--mrr-motion-overlay) var(--mrr-ease-out);
  }

  .main-sidebar-container:not(.main-sidebar-leave-active) + .sub-sidebar-container {
    left: var(--g-main-sidebar-width);
  }

  .main-container {
    display: flex;
    flex-direction: column;
    min-height: 100%;
    margin-left: calc(var(--g-main-sidebar-actual-width) + var(--g-sub-sidebar-actual-width));
    background: transparent;
    transition: margin-left var(--mrr-motion-move) var(--mrr-ease-switch);

    .topbar-pinned:not(.topbar-retracted) + .main,
    .topbar-pinned:focus-within + .main {
      --g-page-pinned-topbar-height: calc(var(--g-tabbar-actual-height) + var(--g-toolbar-actual-height) + 1px);
    }

    .main {
      /* 页面内吸顶控件只避让仍可见的顶栏；工作区初始留白保持不变。 */
      --g-page-sticky-start: calc(var(--g-header-actual-height) + var(--g-page-pinned-topbar-height, 0px));
      --g-page-bars-height: calc(var(--g-tabbar-actual-height) + var(--g-toolbar-actual-height));

      position: relative;
      flex: auto;
      min-width: 0;

      /* 顶部栏已由外边距留位，短页不能再次计入最小高度。 */
      min-height: calc(100vh - var(--g-header-actual-height) - var(--g-page-bars-height));

      /* 工作区留白与页面间距同一档（16–24px），不再出现 18/28 这类网格外数值。 */
      padding: clamp(var(--mrr-space-4), 2vw, var(--mrr-page-gap));
      margin: var(--g-page-bars-height) 0 0;
      overflow: hidden;

      /* overflow: clip 同样裁剪内容，但不产生滚动容器——页面内 position: sticky
       * 才能相对窗口滚动生效（如 UI 组件页左侧目录）。Chrome 86 不支持 clip，
       * 回退到 hidden，sticky 失效为既有状态。 */
      overflow: clip;
      background-color: var(--mrr-workspace-bg);
    }
  }
}

@media (max-width: 760px) {
  .wrapper .main-container .main {
    padding: var(--mrr-space-4);
  }
}

.mobile-sidebar-mask {
  position: fixed;
  inset: 0;
  z-index: var(--mrr-z-sidebar-mask);
  visibility: hidden;
  padding: 0;
  background: rgb(0 0 0 / 50%);
  border: 0;
  opacity: 0;
  transition:
    opacity var(--mrr-motion-overlay) var(--mrr-ease-out),
    visibility 0s linear var(--mrr-motion-overlay);

  &.is-visible {
    visibility: visible;
    opacity: 1;
    transition-delay: 0s;
  }
}
</style>
