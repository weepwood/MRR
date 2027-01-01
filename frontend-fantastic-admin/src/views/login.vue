<script setup lang="ts">
/* eslint-disable antfu/if-newline, curly, import/consistent-type-specifier-style */
import { useDocumentVisibility, useMediaQuery, useResizeObserver } from '@vueuse/core'
import { LayoutDashboard as DataBoard, FileText as Document, LockKeyhole as Lock } from 'lucide-vue-next'
import { nextTick, onBeforeUnmount } from 'vue'
import {
  type ClientEnvironmentProbe,
  getPublicClientEnvironment,
} from '@/api/modules/client-environment'
import {
  DEFAULT_LOGIN_PAGE_SETTINGS,
  getPublicLoginPageSettings,
  LOGIN_PAGE_SETTINGS_UPDATED_EVENT,
  type LoginPageSettings,
} from '@/api/modules/login-page-settings'
import LoginForm from '@/components/AccountForm/LoginForm.vue'
import RegisterForm from '@/components/AccountForm/RegisterForm.vue'
import SystemAdminContactPopover from '@/components/SystemAdminContactPopover/index.vue'
import {
  collectDeviceSnapshot,
  collectNetworkSnapshot,
  type DeviceSnapshot,
  evaluateBrowserSupport,
  type NetworkSnapshot,
  parseUserAgent,
  subscribeNetworkChanges,
} from '@/utils/client-environment'
import { copyText } from '@/utils/copy-text'
import { buildLoginEnvironmentView } from '@/utils/login-environment-report'
import { getEnvironmentProbeRetryDelay } from '@/utils/login-environment-retry'
import { isMotionEnabled } from '@/utils/motion-preference'

defineOptions({ name: 'Login' })

type AuthMode = 'login' | 'register'

const route = useRoute()
const router = useRouter()
const settingsStore = useSettingsStore()
const redirect = ref(route.query.redirect?.toString() ?? settingsStore.settings.home.fullPath)
const copy = reactive<LoginPageSettings>({ ...DEFAULT_LOGIN_PAGE_SETTINGS })
const productVersion = __SYSTEM_INFO__.product.version
const authMode = ref<AuthMode>(route.query.mode === 'register' ? 'register' : 'login')
const account = ref('')
const authModeStage = ref<HTMLDivElement | null>(null)
let authStageWidth = 0

function alignAuthActions(element?: Element) {
  const stage = authModeStage.value
  if (!stage) return
  const activeForm = element ?? stage.querySelector(`.${authMode.value}-form`)
  if (!activeForm) return
  const previousHeight = Number.parseFloat(stage.style.getPropertyValue('--auth-form-height')) || 0
  const height = Math.max(previousHeight, activeForm.getBoundingClientRect().height)
  stage.style.setProperty('--auth-form-height', `${height}px`)
}

useResizeObserver(authModeStage, ([entry]) => {
  const width = entry.contentRect.width
  if (authStageWidth && Math.abs(width - authStageWidth) > 1) {
    authModeStage.value?.style.removeProperty('--auth-form-height')
  }
  authStageWidth = width
})

/* ---------------------------------------------------------------------------
 * 接入环境自检：浏览器侧探测 + 服务端回显客户端地址。
 * 探测失败不影响登录流程，仅把徽标状态置为「后端不可达」。
 * ------------------------------------------------------------------------- */
const environmentPanelId = 'login-environment-panel'
const environmentBadge = ref<HTMLButtonElement | null>(null)
const environmentOpen = ref(false)
let environmentKeyboardFocusRequested = false
const environmentProbing = ref(false)
const environmentUserAgent = typeof navigator === 'undefined' ? '' : navigator.userAgent
const browserInfo = parseUserAgent(environmentUserAgent)
const browserSupport = evaluateBrowserSupport(browserInfo)
const networkSnapshot = ref<NetworkSnapshot>(collectNetworkSnapshot())
const deviceSnapshot = ref<DeviceSnapshot>(collectDeviceSnapshot())
const visibility = useDocumentVisibility()
const brandMotion = computed(() => {
  const { hardwareConcurrency: cores, deviceMemoryGb: memory } = deviceSnapshot.value
  // 沿用低配终端的保守阈值。部分浏览器只提供逻辑处理器数，此时仅点亮较小的上层。
  if (visibility.value !== 'visible' || networkSnapshot.value.saveData
    || !cores || cores <= 4 || (memory !== null && memory <= 4)) {
    return 'off'
  }
  return memory === null ? 'top' : 'full'
})

const brandArt = ref<HTMLElement>()
const finePointer = useMediaQuery('(min-width: 901px) and (hover: hover) and (pointer: fine) and (prefers-reduced-motion: no-preference)')
const canFollow = computed(() => brandMotion.value === 'full' && finePointer.value)
let followFrame = 0

function resetBrandArt() {
  cancelAnimationFrame(followFrame)
  followFrame = 0
  brandArt.value?.style.removeProperty('--shift-x')
  brandArt.value?.style.removeProperty('--shift-y')
}

function followPointer(event: PointerEvent) {
  if (!canFollow.value || event.pointerType !== 'mouse' || followFrame) return
  const { clientX, clientY } = event
  followFrame = requestAnimationFrame(() => {
    followFrame = 0
    const art = brandArt.value
    if (!art?.parentElement || !isMotionEnabled()) return
    const rect = art.parentElement.getBoundingClientRect()
    if (!rect.width || !rect.height) return
    // 仅装饰层使用位移变量，避免触发标题和表单的响应式更新。
    art.style.setProperty('--shift-x', `${Math.round(((clientX - rect.left) / rect.width - 0.5) * 36)}px`)
    art.style.setProperty('--shift-y', `${Math.round(((clientY - rect.top) / rect.height - 0.5) * 24)}px`)
  })
}

watch(canFollow, resetBrandArt)
onBeforeUnmount(resetBrandArt)

const clientProbe = ref<ClientEnvironmentProbe | null>(null)
const environmentSampledAt = ref(Date.now())
const localCurrentTime = ref(formatLocalDateTime(new Date()))
let localClockTimer: number | undefined
let environmentRetryTimer: number | undefined
let environmentProbeFailureCount = 0
let loginViewActive = true
const environmentView = computed(() => buildLoginEnvironmentView(
  browserInfo,
  networkSnapshot.value,
  deviceSnapshot.value,
  browserSupport,
  clientProbe.value,
  environmentUserAgent,
  environmentSampledAt.value,
))

function formatLocalDateTime(value: Date): string {
  const pad = (part: number) => String(part).padStart(2, '0')
  return `${value.getFullYear()}-${pad(value.getMonth() + 1)}-${pad(value.getDate())} ${pad(value.getHours())}:${pad(value.getMinutes())}:${pad(value.getSeconds())}`
}

function updateLocalCurrentTime() {
  localCurrentTime.value = formatLocalDateTime(new Date())
}

function focusEnvironmentActionForKeyboard() {
  if (!environmentKeyboardFocusRequested || !environmentOpen.value) return
  document.getElementById(environmentPanelId)
    ?.querySelector<HTMLButtonElement>('.environment-actions button')
    ?.focus()
}

function openEnvironmentForKeyboard() {
  environmentKeyboardFocusRequested = true
  environmentOpen.value = true
  // Teleported popover content can mount after the first Vue update.
  void nextTick(focusEnvironmentActionForKeyboard)
}

function onEnvironmentPopoverShow() {
  updateLocalCurrentTime()
  void nextTick(focusEnvironmentActionForKeyboard)
}

function closeEnvironmentForKeyboard() {
  environmentKeyboardFocusRequested = false
  environmentOpen.value = false
  void nextTick(() => environmentBadge.value?.focus())
}

function clearEnvironmentRetry() {
  if (environmentRetryTimer !== undefined) {
    window.clearTimeout(environmentRetryTimer)
    environmentRetryTimer = undefined
  }
}

function scheduleEnvironmentRetry() {
  clearEnvironmentRetry()
  environmentProbeFailureCount += 1
  const delay = getEnvironmentProbeRetryDelay(environmentProbeFailureCount)
  environmentRetryTimer = window.setTimeout(() => {
    environmentRetryTimer = undefined
    void probeEnvironment(true)
  }, delay)
}

async function probeEnvironment(isAutomaticRetry = false) {
  if (environmentProbing.value || !loginViewActive) return
  if (!isAutomaticRetry) {
    clearEnvironmentRetry()
    environmentProbeFailureCount = 0
  }
  environmentProbing.value = true
  networkSnapshot.value = collectNetworkSnapshot()
  deviceSnapshot.value = collectDeviceSnapshot()
  try {
    const probe = await getPublicClientEnvironment()
    if (!loginViewActive) return
    clientProbe.value = probe
    if (probe.demoUnavailable || (networkSnapshot.value.online && probe.reachable)) {
      clearEnvironmentRetry()
      environmentProbeFailureCount = 0
    }
    else {
      scheduleEnvironmentRetry()
    }
  }
  finally {
    if (loginViewActive) {
      environmentSampledAt.value = Date.now()
      environmentProbing.value = false
    }
  }
}

function handleNetworkChange() {
  networkSnapshot.value = collectNetworkSnapshot()
  void probeEnvironment()
}

async function copyEnvironmentReport() {
  await copyText(environmentView.value.reportText, {
    success: '环境信息已复制，可粘贴给管理员排查',
    failure: '当前浏览器不支持自动复制，请手动选择面板内容',
  })
}

let unsubscribeNetworkChanges: (() => void) | undefined

const features = computed(() => [
  { icon: Document, title: copy.loginFeature1Title, description: copy.loginFeature1Description },
  { icon: DataBoard, title: copy.loginFeature2Title, description: copy.loginFeature2Description },
  { icon: Lock, title: copy.loginFeature3Title, description: copy.loginFeature3Description },
])
const sessionNotice = computed(() => {
  if (authMode.value !== 'login') return undefined
  const status = route.query.session?.toString()
  if (status === 'unavailable') {
    return {
      type: 'warning' as const,
      title: '认证服务暂时不可用，原登录状态已保留。可以稍后刷新重试，或直接重新登录。',
    }
  }
  if (status === 'expired') {
    return {
      type: 'info' as const,
      title: '原登录状态已失效或账号凭据发生变化，请重新登录。',
    }
  }
  return undefined
})

async function loadCopy() {
  Object.assign(copy, await getPublicLoginPageSettings())
}

function handleUpdated(event: Event) {
  const next = (event as CustomEvent<LoginPageSettings>).detail
  if (next) Object.assign(copy, next)
}

function handleLogin() {
  router.push(redirect.value)
}

function showLogin(nextAccount?: string) {
  account.value = nextAccount?.trim() || account.value
  authMode.value = 'login'
}

function showRegister(nextAccount?: string) {
  account.value = nextAccount?.trim() || account.value
  authMode.value = 'register'
}

function handleRegistrationSubmitted(nextAccount?: string) {
  showLogin(nextAccount)
}

onMounted(() => {
  void loadCopy()
  localClockTimer = window.setInterval(updateLocalCurrentTime, 1000)
  window.addEventListener(LOGIN_PAGE_SETTINGS_UPDATED_EVENT, handleUpdated)
  unsubscribeNetworkChanges = subscribeNetworkChanges(handleNetworkChange)
  void probeEnvironment()
})

onBeforeUnmount(() => {
  loginViewActive = false
  window.removeEventListener(LOGIN_PAGE_SETTINGS_UPDATED_EVENT, handleUpdated)
  if (localClockTimer !== undefined) window.clearInterval(localClockTimer)
  clearEnvironmentRetry()
  if (unsubscribeNetworkChanges) unsubscribeNetworkChanges()
})
</script>

<template>
  <main class="login-page">
    <section class="login-shell" :class="{ 'is-register': authMode === 'register' }" :aria-label="`${copy.systemName}${authMode === 'register' ? '注册申请' : '登录'}`">
      <aside class="brand-panel" @pointermove="followPointer" @pointerleave="resetBrandArt" @pointercancel="resetBrandArt">
        <div ref="brandArt" class="brand-art" :data-motion-level="brandMotion" aria-hidden="true">
          <span class="glow-top" />
          <span class="glow-right" />
          <span class="glow-left" />
        </div>
        <div class="brand-heading">
          <span>{{ copy.systemEnglishName }}</span>
          <h1>{{ copy.systemName }}</h1>
          <small v-if="copy.organizationName">{{ copy.organizationName }}</small>
          <p>{{ copy.systemDescription }}</p>
        </div>

        <div v-if="copy.loginFeatureEnabled" class="feature-list">
          <article v-for="item in features" :key="item.title" class="brand-glass">
            <span class="feature-icon"><el-icon><component :is="item.icon" /></el-icon></span>
            <div>
              <strong>{{ item.title }}</strong>
              <p>{{ item.description }}</p>
            </div>
          </article>
        </div>

        <div class="brand-footer">
          <!--
            trigger-keys 置空的原因：Element Plus 的触发器默认把 Enter / Space 当作 toggle，
            而徽章自己用 @keydown.enter 打开面板 —— 同一个按键两处都命中，EP 看到「已经打开」
            就立刻请求关闭，hide-after(220ms) 后真正隐藏并把焦点弹回徽章，键盘用户刚看到的
            诊断面板会自己消失。键盘开合统一由本组件的 keydown 处理，EP 只保留指针悬停这一条通道。
          -->
          <el-popover
            v-model:visible="environmentOpen"
            placement="top-start"
            :width="760"
            :popper-style="{ maxWidth: 'calc(100vw - 24px)' }"
            trigger="hover"
            :trigger-keys="[]"
            :show-after="120"
            :hide-after="220"
            popper-class="login-environment-popper"
            @show="onEnvironmentPopoverShow"
            @after-enter="focusEnvironmentActionForKeyboard"
            @hide="environmentKeyboardFocusRequested = false"
          >
            <template #reference>
              <button
                ref="environmentBadge"
                type="button"
                class="environment-badge brand-glass"
                :aria-expanded="environmentOpen"
                :aria-controls="environmentPanelId"
                @click="environmentOpen = true"
                @keydown.enter.prevent="openEnvironmentForKeyboard"
                @keydown.space.prevent="openEnvironmentForKeyboard"
                @keydown.esc.prevent.stop="closeEnvironmentForKeyboard"
              >
                <span class="status-dot" :class="`tone-${environmentView.statusTone}`" />
                <span class="product-version">MRR v{{ productVersion }}</span>
                <span class="environment-separator">|</span>
                <span :class="`tone-text-${environmentView.statusTone}`">{{ environmentView.statusLabel }}</span>
                <template v-if="environmentView.clientIpLabel">
                  <span class="environment-separator environment-detail">|</span>
                  <span class="environment-ip-label environment-detail">客户端 IP</span>
                  <span class="environment-mono environment-detail">{{ environmentView.clientIpLabel }}</span>
                </template>
                <template v-if="environmentView.browserLabel">
                  <span class="environment-separator environment-detail">|</span>
                  <span class="environment-detail">{{ environmentView.browserLabel }}</span>
                </template>
              </button>
            </template>

            <section
              :id="environmentPanelId"
              class="environment-panel"
              aria-label="客户端接入环境"
              @keydown.esc.prevent.stop="closeEnvironmentForKeyboard"
            >
              <header class="environment-panel__header">
                <div>
                  <span class="environment-panel__eyebrow">连接诊断</span>
                  <h2>客户端环境</h2>
                </div>
                <span class="environment-status" :class="`tone-text-${environmentView.statusTone}`">
                  <span class="status-dot" :class="`tone-${environmentView.statusTone}`" />
                  {{ environmentView.statusLabel }}
                </span>
              </header>

              <div class="environment-groups">
                <section
                  v-for="group in environmentView.groups"
                  :key="group.key"
                  class="environment-group"
                  :class="`environment-group--${group.key}`"
                >
                  <h3>{{ group.title }}</h3>
                  <dl>
                    <div
                      v-for="item in group.items"
                      :key="item.label"
                      class="environment-item"
                      :class="{ 'environment-item--single-line': item.label === '服务器时间' }"
                    >
                      <dt>
                        <span>{{ item.label }}</span>
                        <MrrTooltip
                          v-if="group.key === 'address' && item.label === '客户端 IP'"
                          aria-label="客户端 IP"
                          content="客户端 IP 由服务端识别；若与预期不符，请联系管理员核对反向代理配置。"
                        >
                          <button type="button" class="environment-item-info" aria-label="客户端 IP 说明">
                            <FaIcon name="i-lucide:info" aria-hidden="true" />
                          </button>
                        </MrrTooltip>
                      </dt>
                      <dd
                        :class="item.tone ? `tone-text-${item.tone}` : undefined"
                        v-text="item.value"
                      />
                    </div>
                    <div v-if="group.key === 'client'" class="environment-item">
                      <dt>本机当前时间</dt>
                      <dd>{{ localCurrentTime }}</dd>
                    </div>
                  </dl>
                </section>
              </div>

              <div class="environment-footer">
                <p v-if="browserSupport.reason" class="environment-warning">
                  <FaIcon name="i-lucide:triangle-alert" />
                  <span>{{ browserSupport.reason }}</span>
                </p>
                <div class="environment-actions">
                  <button type="button" :aria-disabled="environmentProbing" @click="probeEnvironment()">
                    {{ environmentProbing ? '检测中…' : '重新检测' }}
                  </button>
                  <button type="button" class="is-primary" @click="copyEnvironmentReport">
                    复制环境信息
                  </button>
                </div>
              </div>
            </section>
          </el-popover>
        </div>
      </aside>

      <section class="form-panel">
        <div class="auth-mode-switch" :class="{ 'is-register': authMode === 'register' }" role="tablist" aria-label="登录或注册">
          <button type="button" :class="{ active: authMode === 'login' }" role="tab" :aria-selected="authMode === 'login'" @click="showLogin()">
            账号登录
          </button>
          <button type="button" :class="{ active: authMode === 'register' }" role="tab" :aria-selected="authMode === 'register'" @click="showRegister()">
            注册申请
          </button>
        </div>

        <div class="form-panel__content">
          <el-alert
            v-if="sessionNotice"
            class="session-notice"
            :type="sessionNotice.type"
            :title="sessionNotice.title"
            :closable="false"
            show-icon
          />
          <div ref="authModeStage" class="auth-mode-stage">
            <Transition
              :name="authMode === 'register' ? 'auth-mode-forward' : 'auth-mode-backward'"
              :css="isMotionEnabled()"
              @before-leave="alignAuthActions"
              @enter="alignAuthActions"
            >
              <LoginForm
                v-if="authMode === 'login'"
                :key="`login-${account}`"
                :account="account"
                @on-login="handleLogin"
                @on-register="showRegister"
              />
              <RegisterForm
                v-else
                :key="`register-${account}`"
                :account="account"
                @on-register="handleRegistrationSubmitted"
              />
            </Transition>
            <span :key="authMode" class="auth-mode-edge" aria-hidden="true" />
          </div>

          <SystemAdminContactPopover
            class="login-admin-contact"
            :visible="copy.systemAdminContactVisible"
            :display-name="copy.systemAdminDisplayName"
            :department="copy.systemAdminDepartment"
            :phone="copy.systemAdminPhone"
            :extension="copy.systemAdminExtension"
            :email="copy.systemAdminEmail"
            :service-hours="copy.systemAdminServiceHours"
            :description="copy.systemAdminDescription"
          />
        </div>
      </section>
    </section>

    <FaCopyright class="copyright" />
  </main>
</template>

<style scoped>
/* stylelint-disable @stylistic/block-closing-brace-newline-after, @stylistic/selector-list-comma-newline-after, @stylistic/string-quotes, at-rule-empty-line-before, media-feature-range-notation, order/properties-order, rule-empty-line-before */
.login-page {
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
  min-height: 100vh;
  min-height: 100dvh;
  padding: var(--mrr-space-5);
  color: var(--mrr-foreground);
  background-color: var(--mrr-app-shell-bg);
}
.environment-badge {
  display: inline-flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  max-width: 100%;
  padding: 7px 12px;
  font-family: inherit;
  font-size: 12px;
  font-weight: 650;
  color: var(--mrr-muted-foreground);
  text-align: left;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-control-radius);
  box-shadow: var(--mrr-shadow-xs);
  transition: color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out), box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out), transform var(--mrr-motion-press) var(--mrr-ease-out);
}

/*
 * 悬停/展开态只保留描边与位移：原先那圈写死的蓝色光晕 rgb(37 99 235 / 8%)
 * 切到暖色主题后成了唯一的冷色残留，且与描边反馈重复。
 */
.environment-badge:hover,
.environment-badge[aria-expanded='true'] {
  color: var(--mrr-foreground);
  background: var(--mrr-card);
  border-color: var(--mrr-primary);
  box-shadow: var(--mrr-shadow-xs);
  transform: var(--mrr-motion-decor, translateY(-1px));
}
.environment-badge:focus-visible { outline: 2px solid var(--mrr-primary); outline-offset: 3px; }
.environment-badge[aria-expanded='true'] { border-color: var(--mrr-primary); }
.environment-separator { color: var(--mrr-border-strong); }
.environment-ip-label { font-size: 10px; font-weight: 600; color: var(--mrr-muted-foreground); }
.environment-mono { font-family: inherit; font-size: 11px; }
.status-dot { flex: 0 0 auto; width: 7px; height: 7px; border-radius: 50%; }
.status-dot.tone-ok { background: var(--color-success); box-shadow: none; }
.status-dot.tone-warn { background: var(--color-warning); box-shadow: none; }
.status-dot.tone-danger { background: var(--color-danger); box-shadow: none; }
.status-dot.tone-neutral { background: var(--mrr-border-strong); box-shadow: none; }
.tone-text-ok { color: var(--mrr-tone-success-ink); }
.tone-text-warn { color: var(--mrr-tone-warning-ink); }
.tone-text-danger { color: var(--mrr-tone-danger-ink); }
.tone-text-neutral { color: var(--mrr-muted-foreground); }
.product-version { font-family: inherit; font-size: 11px; color: var(--mrr-tone-primary-ink); }
.environment-panel { max-height: min(68vh, 620px); padding: 0; margin: 0; overflow-y: auto; background: transparent; border: 0; box-shadow: none; scrollbar-color: var(--mrr-border-strong) transparent; scrollbar-width: thin; }
.environment-panel__header { display: flex; gap: var(--mrr-space-4); align-items: center; justify-content: space-between; padding: 0; margin-bottom: var(--mrr-space-2); }
.environment-panel__eyebrow { font-size: var(--mrr-font-size-xs); font-weight: 750; color: var(--mrr-tone-primary-ink); letter-spacing: 0.08em; }
.environment-panel__header h2 { margin: 3px 0 0; font-size: 16px; font-weight: 750; color: var(--mrr-foreground); }
.environment-status { display: inline-flex; flex: 0 0 auto; gap: var(--mrr-space-2); align-items: center; padding: 6px 10px; font-size: 11px; font-weight: 700; background: var(--mrr-muted); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-pill); }
.environment-status .status-dot { width: 6px; height: 6px; }
.environment-groups { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-3); }
.environment-group { min-width: 0; padding: var(--mrr-space-3); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-md); }
.environment-group--client { grid-column: 1 / -1; }
.environment-group h3 { margin: 0 0 var(--mrr-space-3); font-size: var(--mrr-font-size-xs); font-weight: 750; color: var(--mrr-tone-primary-ink); letter-spacing: 0.08em; }
.environment-group dl { display: grid; gap: 7px; margin: 0; }
.environment-group--client dl { grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: var(--mrr-space-5); }
.environment-item { display: flex; gap: var(--mrr-space-3); align-items: baseline; justify-content: space-between; }
.environment-group--client .environment-item--wide { grid-column: 1 / -1; }
.environment-item dt { display: inline-flex; flex: 0 0 auto; gap: 5px; align-items: center; font-size: 11px; color: var(--mrr-muted-foreground); }
.environment-item-info { display: inline-flex; width: 16px; height: 16px; align-items: center; justify-content: center; padding: 0; color: var(--mrr-muted-foreground); cursor: help; background: transparent; border: 0; border-radius: 50%; }
.environment-item-info:hover, .environment-item-info:focus-visible { color: var(--mrr-tone-primary-ink); outline: none; }
.environment-item-info :deep(svg) { width: 13px; height: 13px; }
.environment-item dd { margin: 0; font-size: 12px; font-weight: 600; color: var(--mrr-foreground); text-align: right; overflow-wrap: anywhere; }
.environment-item--single-line dd { white-space: nowrap; }
.environment-footer { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: var(--mrr-space-3); align-items: center; margin-top: var(--mrr-space-2); }
.environment-warning { display: flex; flex: 1 1 100%; gap: var(--mrr-space-2); align-items: center; margin: 0; font-size: 11px; color: var(--color-warning); }
.environment-actions { grid-column: 1 / -1; display: flex; gap: var(--mrr-space-2); justify-content: flex-end; }
.environment-actions button { height: var(--mrr-control-height); padding: 0 12px; font-family: inherit; font-size: 11px; font-weight: 650; color: var(--mrr-muted-foreground); cursor: pointer; background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-control-radius); transition: color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out), border-color var(--mrr-motion-feedback) var(--mrr-ease-out); }
.environment-actions button:hover:not(:disabled):not([aria-disabled="true"]) { color: var(--mrr-tone-primary-ink); background-color: var(--el-color-primary-light-9); border-color: var(--el-color-primary-light-5); }
.environment-actions button[aria-disabled="true"] { cursor: default; opacity: 0.6; }
.environment-actions button.is-primary { color: var(--mrr-tone-primary-ink); background: var(--mrr-tone-primary-soft); border-color: var(--mrr-tone-primary-border); }
.environment-actions button.is-primary:hover:not(:disabled):not([aria-disabled="true"]) { color: var(--mrr-primary-foreground); background-color: var(--color-primary-hover); border-color: var(--color-primary-hover); }
:global(.login-environment-popper.el-popover) { padding: 18px; color: var(--mrr-popover-foreground); background: var(--mrr-popover); border-color: var(--mrr-border); border-radius: var(--mrr-radius-lg); box-shadow: var(--mrr-shadow-lg); }
.login-shell {
  align-self: center;
  display: grid;
  grid-template-columns: minmax(0, 1.02fr) minmax(420px, 0.98fr);
  width: min(1120px, 100%);
  min-height: 580px;
  margin: var(--mrr-space-6) auto;
  overflow: hidden;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-2xl);
  box-shadow: var(--mrr-shadow-md);
}
.brand-panel {
  --light-main: var(--mrr-primary);
  --light-left: var(--mrr-primary);
  --light-right: var(--mrr-primary);

  position: relative;
  display: flex;
  flex-direction: column;
  padding: 48px;
  overflow: hidden;

  /* 渐变层在 Chrome 86 会整条失效，实色底单独声明，避免品牌区与表单区失去分层。 */
  background-color: var(--mrr-muted);
  background-image: none;
  border-right: 1px solid var(--mrr-border);
}
.brand-art {
  position: absolute;
  inset: 0;
  overflow: hidden;
  pointer-events: none;
}

/* 外层只跟随鼠标，内层独立漂移。渐变本身不逐帧变化。 */
.brand-art span {
  position: absolute;
  width: 84%;
  height: 69%;
}
.brand-art span::before {
  display: block;
  width: 100%;
  height: 100%;
  content: '';
  background: radial-gradient(ellipse closest-side, currentcolor 8%, transparent 100%);
  opacity: 0.2;
}
.glow-top {
  --drift: translate(-77%, 48%);
  --depth: 1;

  top: -18%;
  right: -20%;
  color: var(--light-main);
}
.glow-right {
  --drift: translate(-78%, 12%);
  --depth: 0.75;

  right: -19%;
  bottom: -5%;
  color: var(--light-left);
}
.glow-left {
  --drift: translate(84%, -46%);
  --depth: 0.45;

  bottom: -15%;
  left: -24%;
  color: var(--light-right);
}

@media (min-width: 901px) and (prefers-reduced-motion: no-preference) {
  html:not([data-motion='off']) .brand-art[data-motion-level='full'] span {
    transform: translate(calc(var(--depth) * var(--shift-x, 0%)), calc(var(--depth) * var(--shift-y, 0%)));
    transition: transform var(--mrr-motion-glow-follow) var(--mrr-ease-out);
  }
  html:not([data-motion='off']) .brand-art[data-motion-level='top'] .glow-top::before,
  html:not([data-motion='off']) .brand-art[data-motion-level='full'] .glow-top::before {
    animation: glow-drift var(--mrr-motion-glow-drift) ease-in-out -1s infinite alternate;
  }
  html:not([data-motion='off']) .brand-art[data-motion-level='full'] .glow-right::before {
    animation: glow-drift calc(var(--mrr-motion-glow-drift) + 1 * var(--mrr-motion-loop)) ease-in-out -10s infinite alternate;
  }
  html:not([data-motion='off']) .brand-art[data-motion-level='full'] .glow-left::before {
    animation: glow-drift calc(var(--mrr-motion-glow-drift) + 2 * var(--mrr-motion-loop)) ease-in-out -2s infinite alternate;
  }
}
@keyframes glow-drift {
  from { opacity: 0.2; transform: translate(0, 0); }
  to { opacity: 0.27; transform: var(--drift); }
}
.brand-heading > span::before {
  display: inline-block;
  width: 22px;
  height: 3px;
  margin-right: 9px;
  vertical-align: middle;
  content: '';
  background: currentcolor;
  border-radius: 2px;
}
.brand-heading { position: relative; z-index: 1; max-width: 500px; overflow-wrap: anywhere; }
.brand-heading > span { font-size: 11px; font-weight: 750; color: var(--mrr-foreground); text-transform: uppercase; letter-spacing: 0.1em; }
.brand-heading h1 { font-weight: 600; margin: var(--mrr-space-3) 0 0; font-size: clamp(30px, 4vw, 42px); line-height: 1.14; letter-spacing: -0.035em; }
.brand-heading small { display: block; margin-top: var(--mrr-space-2); font-size: 12px; color: var(--mrr-foreground); }
.brand-heading p { max-width: 440px; margin: var(--mrr-space-4) 0 0; font-size: 14px; line-height: 1.75; color: var(--mrr-foreground); opacity: 0.72; }
.feature-list { position: relative; z-index: 1; display: grid; gap: var(--mrr-space-3); margin-top: var(--mrr-space-8); }
.feature-list article { display: flex; gap: var(--mrr-space-3); align-items: flex-start; padding: var(--mrr-space-4); overflow-wrap: anywhere; background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-lg); }

/*
 * 图标盒与右侧「标题 + 说明」两行文案同高（20 + 2 + 18 = 40），刻度与
 * 账号信息卡 / 登录须知卡完全一致（LoginForm.vue 同名注释），两行文案
 * 必须写死行高，否则字号一动图标就不再对齐。
 */
.feature-icon { display: grid; flex: 0 0 auto; width: 40px; height: 40px; font-size: 20px; color: var(--mrr-tone-primary-ink); background: var(--mrr-tone-primary-soft); border: 1px solid var(--mrr-tone-primary-border); border-radius: var(--mrr-radius-md); place-items: center; }
.feature-list strong { display: block; font-size: 14px; line-height: 20px; }
.feature-list p { margin: 2px 0 0; font-size: 12px; line-height: 18px; color: var(--mrr-muted-foreground); }
.brand-footer { position: relative; z-index: 1; display: flex; gap: var(--mrr-space-2); align-items: center; margin-top: auto; padding-top: var(--mrr-space-6); font-size: 11px; color: var(--mrr-muted-foreground); }
.form-panel { --auth-input-height: 38px; --auth-switch-duration: var(--mrr-motion-overlay); --auth-switch-ease: var(--mrr-ease-switch); display: flex; flex-direction: column; gap: var(--mrr-space-4); min-width: 0; padding: 44px 48px; background: var(--mrr-card); }
.form-panel__content { display: flex; flex-direction: column; justify-content: flex-start; gap: var(--mrr-space-4); min-width: 0; }

/* 切换器与下方表单卡同处一列，圆角必须同源，否则两层外框对不齐。 */

/* The 1px border is part of the distance between visible contours. */
.auth-mode-switch {
  --auth-switch-inset: var(--mrr-space-1);
  --auth-switch-border: 1px;
  --auth-switch-radius: var(--mrr-radius-lg);
  --auth-switch-inner-radius: max(0px, calc(var(--auth-switch-radius) - var(--auth-switch-inset) - var(--auth-switch-border)));

  position: relative;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--auth-switch-inset);
  padding: var(--auth-switch-inset);
  margin: 0;
  background: var(--mrr-muted);
  border: var(--auth-switch-border) solid var(--mrr-border);
  border-radius: var(--auth-switch-radius);
}
.auth-mode-switch::before { position: absolute; top: var(--auth-switch-inset); bottom: var(--auth-switch-inset); left: var(--auth-switch-inset); width: calc(50% - 1.5 * var(--auth-switch-inset)); pointer-events: none; content: ''; background: var(--mrr-card); border-radius: var(--auth-switch-inner-radius); box-shadow: var(--mrr-shadow-xs); transform: translateX(0); transition: transform var(--auth-switch-duration) var(--auth-switch-ease); }
.auth-mode-switch.is-register::before { transform: translateX(calc(100% + var(--auth-switch-inset))); }
.auth-mode-switch button { position: relative; z-index: 1; height: var(--mrr-control-height); min-height: var(--mrr-control-height); padding: 0 14px; font-size: 13px; font-weight: 650; color: var(--mrr-muted-foreground); background: transparent; border-radius: var(--auth-switch-inner-radius); transition: color var(--mrr-motion-feedback) var(--mrr-ease-out); }
.auth-mode-switch button.active { color: var(--mrr-foreground); }
.session-notice { margin-top: 0; }
.login-admin-contact { display: flex; justify-content: flex-end; margin-top: 0; }

/* 留出焦点轮廓空间；退出表单脱离文档流，滑动只在表单窗口内呈现。 */
.auth-mode-stage { position: relative; min-width: 0; padding: var(--mrr-space-1); margin: calc(0px - var(--mrr-space-1)); overflow: hidden; }
.auth-mode-stage > :deep(.auth-mode-forward-leave-active),
.auth-mode-stage > :deep(.auth-mode-backward-leave-active) { position: absolute; top: var(--mrr-space-1); left: var(--mrr-space-1); width: calc(100% - var(--mrr-space-1) - var(--mrr-space-1)); pointer-events: none; }

/* 柔边固定在裁切窗口，随进入表单一起启动。反向切换时用新节点重播。 */
.auth-mode-edge {
  position: absolute;
  z-index: 1;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
  background: linear-gradient(to right, var(--mrr-card), transparent 24px, transparent calc(100% - 24px), var(--mrr-card));
  opacity: 0;
}

.auth-mode-stage > :deep(.auth-mode-forward-enter-to ~ .auth-mode-edge),
.auth-mode-stage > :deep(.auth-mode-backward-enter-to ~ .auth-mode-edge) {
  animation: auth-edge-fade var(--auth-switch-duration) linear;
}

@keyframes auth-edge-fade {
  0%, 100% { opacity: 0; }
  15%, 64% { opacity: 1; }
}

.copyright { width: 100%; padding: var(--mrr-space-4) 0 0; margin: 0; }

/* Static colors remain readable on Chrome 86; blending is enhancement only. */
@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .login-page {
    background-image:
      radial-gradient(ellipse at top left, color-mix(in srgb, var(--mrr-primary) 3%, transparent), transparent 52%),
      radial-gradient(ellipse at bottom right, color-mix(in srgb, var(--mrr-primary) 3%, transparent), transparent 48%);
  }

  /* 表单后方只有静态柔光，使用半透明叠色和内高光，切换时无需额外模糊图层。 */
  .form-panel {
    --light-main: var(--mrr-primary);
    --light-left: var(--color-info);

    background-image:
      radial-gradient(ellipse at top right, color-mix(in srgb, var(--light-main) 10%, transparent), transparent 66%),
      radial-gradient(ellipse at bottom left, color-mix(in srgb, var(--light-left) 9%, transparent), transparent 62%);
  }
  .form-panel :deep(.login-notice), .form-panel :deep(.review-flow) {
    --surface-tint: var(--color-info);
    --surface-strength: 9%;
  }
  .form-panel :deep(.login-fields-card), .form-panel :deep(.form-section) {
    --surface-tint: var(--light-main);
    --surface-strength: 4%;
  }
  .form-panel :deep(.login-notice), .form-panel :deep(.review-flow), .form-panel :deep(.login-fields-card), .form-panel :deep(.form-section) {
    --surface-light: color-mix(in srgb, var(--mrr-card) 82%, transparent);

    background:
      linear-gradient(120deg, var(--surface-light), transparent 45%, var(--surface-light) 98%),
      color-mix(in srgb, var(--surface-tint) var(--surface-strength), transparent);
    border-color: color-mix(in srgb, var(--surface-tint) 12%, var(--mrr-border));
    box-shadow:
      inset 0 1px 2px rgb(255 255 255 / 26%),
      inset 0 -1px 3px color-mix(in srgb, var(--surface-tint) 6%, transparent),
      0 1px 4px color-mix(in srgb, var(--mrr-foreground) 5%, transparent);
  }
  .form-panel :deep(.login-notice p), .form-panel :deep(.review-flow__summary p), .form-panel :deep(.login-fields-card__heading p) {
    color: color-mix(in srgb, var(--mrr-muted-foreground) 82%, var(--mrr-foreground));
  }

  .form-panel :deep(.review-flow__steps .is-current) {
    color: color-mix(in srgb, var(--color-info) 38%, var(--mrr-foreground));
  }
  .form-panel :deep(.review-flow__steps .is-current b) {
    color: var(--mrr-card);
    background: color-mix(in srgb, var(--color-info) 38%, var(--mrr-foreground));
  }

  @media (prefers-reduced-transparency: reduce), (forced-colors: active) {
    .form-panel, .form-panel :deep(.login-notice), .form-panel :deep(.review-flow), .form-panel :deep(.login-fields-card), .form-panel :deep(.form-section) {
      background: var(--mrr-card);
      box-shadow: none;
    }
  }

  .environment-badge[aria-expanded='true'] { border-color: color-mix(in srgb, var(--mrr-primary) 58%, var(--mrr-border)); }
  .status-dot.tone-ok { box-shadow: 0 0 0 3px color-mix(in srgb, var(--color-success) 15%, transparent); }
  .status-dot.tone-warn { box-shadow: 0 0 0 3px color-mix(in srgb, var(--color-warning) 15%, transparent); }
  .status-dot.tone-danger { box-shadow: 0 0 0 3px color-mix(in srgb, var(--color-danger) 15%, transparent); }
  .status-dot.tone-neutral { box-shadow: 0 0 0 3px color-mix(in srgb, var(--mrr-border-strong) 18%, transparent); }
  .environment-group { background: color-mix(in srgb, var(--mrr-card) 68%, transparent); border-color: color-mix(in srgb, var(--mrr-border) 72%, transparent); }
  .environment-actions button.is-primary { background: color-mix(in srgb, var(--mrr-primary) 8%, var(--mrr-card)); border-color: color-mix(in srgb, var(--mrr-primary) 32%, var(--mrr-border)); }
  .brand-panel {
    --light-main: color-mix(in srgb, var(--mrr-primary) 55%, var(--mrr-card));
    --light-left: color-mix(in srgb, var(--mrr-primary) 40%, var(--mrr-card));
    --light-right: color-mix(in srgb, var(--mrr-primary) 64%, var(--mrr-card));

    background-color: color-mix(in srgb, var(--light-main) 6%, var(--mrr-card));
    background-image:
      radial-gradient(ellipse at top left, color-mix(in srgb, var(--light-main) 9%, transparent), transparent 53%),
      radial-gradient(ellipse at bottom right, color-mix(in srgb, var(--light-left) 6%, transparent), transparent 55%);
  }

  /* 从页面底色提取相邻色相，旧浏览器沿用上方同色系混色。 */
  @supports (color: hsl(from red h s l)) {
    .brand-panel, .form-panel {
      --light-main: hsl(from var(--mrr-app-shell-bg) calc(h - 6) 88 71);
      --light-left: hsl(from var(--mrr-app-shell-bg) calc(h - 41) 76 67);
      --light-right: hsl(from var(--mrr-app-shell-bg) calc(h + 47) 85 78);
    }
  }
  .brand-heading > span { color: color-mix(in srgb, var(--mrr-primary) 48%, var(--mrr-foreground)); }
  .brand-heading small { color: color-mix(in srgb, var(--mrr-primary) 48%, var(--mrr-foreground)); }
  .brand-glass {
    position: relative;
    background: color-mix(in srgb, var(--mrr-card) 78%, transparent);
    border-color: color-mix(in srgb, var(--mrr-card) 68%, transparent);
    box-shadow:
      inset 0 1px 3px rgb(255 255 255 / 24%),
      inset 0 -2px 6px color-mix(in srgb, var(--mrr-card) 26%, transparent),
      0 4px 12px color-mix(in srgb, var(--mrr-foreground) 6%, transparent);
  }

  /* 窄高光只覆盖轮廓，不改变卡片内文字的颜色。 */
  @supports (mask-composite: exclude) {
    .brand-glass::before {
      position: absolute;
      inset: -1px;
      padding: 1.5px;
      pointer-events: none;
      content: '';
      background: linear-gradient(115deg, white 4%, transparent 22%, white 34%, transparent 52%, white 74%, transparent 92%, white);
      border-radius: inherit;
      opacity: 0.78;
      mask: linear-gradient(white 0 0) content-box, linear-gradient(white 0 0);
      mask-composite: exclude;
    }
  }
  .feature-list p { color: color-mix(in srgb, var(--mrr-muted-foreground) 82%, var(--mrr-foreground)); }
  .feature-icon {
    --icon-tint: var(--light-main);

    color: color-mix(in srgb, var(--icon-tint) 52%, var(--mrr-foreground));
    background: color-mix(in srgb, var(--icon-tint) 10%, transparent);
    border-color: color-mix(in srgb, var(--icon-tint) 19%, transparent);
  }
  .feature-list article:nth-child(2) .feature-icon { --icon-tint: var(--light-left); }
  .feature-list article:nth-child(3) .feature-icon { --icon-tint: var(--light-right); }

  @media (min-width: 901px) and (prefers-reduced-motion: no-preference) {
    @supports (backdrop-filter: blur(8px)) {
      html:not([data-motion='off']) .brand-art[data-motion-level='full'] ~ * .brand-glass {
        background:
          linear-gradient(115deg, color-mix(in srgb, var(--mrr-card) 30%, transparent), transparent 42%, transparent 75%, color-mix(in srgb, var(--mrr-card) 15%, transparent)),
          color-mix(in srgb, var(--mrr-card) 60%, transparent);
        background-clip: padding-box;
        backdrop-filter: blur(8px) saturate(135%);
        border-color: transparent;
      }
    }
  }

  .brand-glass.environment-badge:hover, .brand-glass.environment-badge[aria-expanded='true'] {
    outline: 1px solid color-mix(in srgb, var(--mrr-primary) 55%, transparent);
    outline-offset: -1px;
  }
  .brand-glass.environment-badge:focus-visible {
    outline: 2px solid var(--mrr-primary);
    outline-offset: 3px;
  }

  @media (min-width: 901px) and (hover: hover) and (pointer: fine) and (prefers-reduced-motion: no-preference) {
    html:not([data-motion='off']) .brand-art[data-motion-level='full'] ~ * .brand-glass::after {
      position: absolute;
      top: -2px;
      left: 5%;
      width: 30%;
      height: 3px;
      pointer-events: none;
      content: '';
      background: linear-gradient(90deg, transparent, white, transparent);
      border-radius: 50%;
      box-shadow: 0 1px 8px color-mix(in srgb, var(--mrr-card) 80%, transparent);
      opacity: 0;
    }
    html:not([data-motion='off']) .brand-art[data-motion-level='full'] ~ * .brand-glass:hover::after {
      animation: edge-glint var(--mrr-motion-glint) var(--mrr-ease-switch);
    }
  }

  @media (prefers-reduced-transparency: reduce) {
    .brand-panel .brand-glass {
      background: var(--mrr-card) !important;
      backdrop-filter: none !important;
    }
  }
}

@keyframes edge-glint {
  0% { opacity: 0; transform: translateX(0); }
  40% { opacity: 0.95; }
  100% { opacity: 0; transform: translateX(200%); }
}

.login-shell { animation: login-enter var(--mrr-motion-overlay) var(--mrr-ease-out) both; }
@keyframes login-enter { from { opacity: 0; transform: var(--mrr-motion-decor, translateY(6px)); } to { opacity: 1; transform: none; } }
:global(.auth-mode-forward-enter-active),
:global(.auth-mode-backward-enter-active),
:global(.auth-mode-forward-leave-active),
:global(.auth-mode-backward-leave-active) { transition: transform var(--auth-switch-duration) var(--auth-switch-ease); }
:global(.auth-mode-forward-enter-from),
:global(.auth-mode-backward-leave-to) { transform: translateX(calc(-100% - var(--mrr-space-4))); }
:global(.auth-mode-forward-leave-to),
:global(.auth-mode-backward-enter-from) { transform: translateX(calc(100% + var(--mrr-space-4))); }
@media (max-width: 900px) {
  .login-shell { grid-template-columns: 1fr; width: min(640px, 100%); }
  .brand-panel { padding: 28px; border-right: 0; border-bottom: 1px solid var(--mrr-border); }
  .brand-heading h1 { font-size: 30px; }
  .feature-list { grid-template-columns: repeat(3, minmax(0, 1fr)); margin-top: var(--mrr-space-5); }
  .feature-list article { display: block; padding: var(--mrr-space-3); }
  .feature-list article > div:last-child { margin-top: var(--mrr-space-2); }
  .form-panel { padding: 36px 32px; }
}
@media (max-width: 620px) {
  .login-page { padding: var(--mrr-space-3); }
  .login-shell { min-height: 0; margin: var(--mrr-space-4) auto; border-radius: var(--mrr-radius-xl); }
  .brand-panel { padding: var(--mrr-space-5); }
  .brand-heading h1 { font-size: 25px; }
  .brand-heading p, .feature-list, .glow-left { display: none; }
  .environment-detail { display: none; }
  :global(.login-environment-popper.el-popover) { padding: var(--mrr-space-4); }
  .environment-groups { grid-template-columns: 1fr; }
  .environment-group--client { grid-column: auto; }
  .environment-group--client dl { grid-template-columns: 1fr; }
  .environment-group dl { gap: 5px; }
  .environment-item--single-line dd { white-space: normal; }
  .environment-footer { grid-template-columns: 1fr; }
  .environment-actions { justify-content: flex-end; }
  .form-panel { padding: 30px var(--mrr-space-5); }
}
@media (min-width: 901px) {
  .login-shell { height: 628px; grid-template-rows: minmax(0, 1fr); }
  .brand-panel { min-height: 0; padding: 32px; overflow-y: auto; }
  .brand-heading { margin-top: 28px; }
  .brand-heading h1 { font-size: clamp(29px, 3vw, 36px); }
  .brand-heading p { margin-top: var(--mrr-space-3); }
  .feature-list { gap: var(--mrr-space-3); margin-top: var(--mrr-space-5); }
  .feature-list article { padding: var(--mrr-space-3) var(--mrr-space-4); }

  /* 徽章离底高度与右侧「登录系统」按钮对齐（按钮距壳底 60px，面板自身 padding 32px）。 */
  .brand-footer { flex: none; margin-bottom: 28px; padding-top: clamp(32px, 6vw, 68px); }
  .environment-badge { max-width: 100%; }
  .form-panel { padding: 60px 40px; }
  .form-panel__content { flex: 1; min-height: 0; }
  .auth-mode-stage { flex: 1; min-height: 0; }
  .auth-mode-stage > :deep(form) { height: 100%; }
  .auth-mode-stage > :deep(.auth-mode-forward-leave-active),
  .auth-mode-stage > :deep(.auth-mode-backward-leave-active) { height: calc(100% - var(--mrr-space-1) - var(--mrr-space-1)); }
}
@media (orientation: portrait) {
  .login-shell { align-self: start; }
}
@media (prefers-reduced-motion: reduce) {
  .auth-mode-switch::before { transition: none; }
  :global(.auth-mode-forward-enter-active),
  :global(.auth-mode-forward-leave-active),
  :global(.auth-mode-backward-enter-active),
  :global(.auth-mode-backward-leave-active) { transition-duration: 0.01ms; }
  :global(.auth-mode-forward-enter-from),
  :global(.auth-mode-forward-leave-to),
  :global(.auth-mode-backward-enter-from),
  :global(.auth-mode-backward-leave-to) { transform: none; }
}
</style>
