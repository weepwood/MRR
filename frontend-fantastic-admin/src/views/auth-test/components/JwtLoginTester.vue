<script setup lang="ts">
import type { AuthTestHistoryEvent } from '../types'
import type { AuthTestResult } from '@/api/modules/auth-test'
import { ElMessage } from 'element-plus'
import { Copy as CopyDocument, KeyRound as Key, RefreshCw as Refresh, LogOut as SwitchButton, Eye as View } from 'lucide-vue-next'
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { executeAuthTestRequest } from '@/api/modules/auth-test'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { useUserStore } from '@/store/modules/user'
import { actionDialog, ActionDialogCancelled } from '@/ui/components/ActionDialog'
import { copyText } from '@/utils/copy-text'

const emit = defineEmits<{
  record: [event: AuthTestHistoryEvent]
}>()

type JsonRecord = Record<string, any>

const userStore = useUserStore()
const loading = ref(false)
const result = ref<AuthTestResult | null>(null)
const form = reactive({ account: '', password: '' })
const testedToken = ref(userStore.token || '')
const applying = ref(false)
let disposed = false
onBeforeUnmount(() => { disposed = true })

const hasToken = computed(() => Boolean(testedToken.value.trim()))
const tokenIsCurrent = computed(() => Boolean(
  testedToken.value
  && userStore.token
  && testedToken.value.trim() === userStore.token.trim(),
))
const loginSucceeded = computed(() => Boolean(extractLoginData(result.value?.data).token))
const decodedJwt = computed(() => {
  const token = testedToken.value.trim()
  if (!token) {
    return { header: null, payload: null, error: '' }
  }
  try {
    const parts = token.split('.')
    if (parts.length !== 3) {
      throw new Error('JWT 应包含三个片段')
    }
    return {
      header: decodeJwtPart(parts[0]),
      payload: decodeJwtPart(parts[1]),
      error: '',
    }
  }
  catch (error: unknown) {
    return {
      header: null,
      payload: null,
      error: (error as Error).message || 'JWT 解析失败',
    }
  }
})

function unwrapResultData(value: unknown): JsonRecord {
  if (!value || typeof value !== 'object') {
    return {}
  }
  const root = value as JsonRecord
  return root.data && typeof root.data === 'object' ? root.data as JsonRecord : root
}

function extractLoginData(value: unknown): { token: string } {
  const payload = unwrapResultData(value)
  const nested = payload.data && typeof payload.data === 'object' ? payload.data as JsonRecord : payload
  return {
    token: String(nested.token || nested.accessToken || nested.jwt || ''),
  }
}

function decodeJwtPart(value: string): unknown {
  const normalized = value.replace(/-/g, '+').replace(/_/g, '/')
  const padded = normalized.padEnd(Math.ceil(normalized.length / 4) * 4, '=')
  const binary = atob(padded)
  const bytes = Uint8Array.from(binary, char => char.charCodeAt(0))
  return JSON.parse(new TextDecoder().decode(bytes))
}

function formatJson(value: unknown): string {
  if (value === undefined) {
    return ''
  }
  try {
    return JSON.stringify(value, null, 2)
  }
  catch {
    return String(value)
  }
}

function responseTone(value: AuthTestResult | null) {
  if (!value) {
    return 'neutral'
  }
  return value.status >= 200 && value.status < 300 ? 'success' : 'danger'
}

function record(name: string, method: string, path: string, response: AuthTestResult) {
  emit('record', {
    name,
    method,
    path,
    status: response.status,
    durationMs: response.durationMs,
  })
}

async function sendLogin() {
  if (loading.value) { return }
  if (!form.account.trim() || !form.password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  loading.value = true
  try {
    const response = await executeAuthTestRequest({
      method: 'POST',
      path: '/api/v1/auth/login',
      headers: { 'Content-Type': 'application/json' },
      body: {
        username: form.account.trim(),
        password: form.password,
      },
    })
    result.value = response
    record('登录', 'POST', '/api/v1/auth/login', response)

    const loginData = extractLoginData(response.data)
    if (response.status >= 200 && response.status < 300 && loginData.token) {
      testedToken.value = loginData.token
      ElMessage.success('已取得测试 Token，当前后台会话尚未改变')
    }
  }
  catch (error: unknown) {
    ElMessage.error((error as Error).message || '登录接口测试失败')
  }
  finally {
    loading.value = false
  }
}

async function applyTestSession() {
  const token = testedToken.value.trim()
  if (!token) {
    ElMessage.warning('当前没有可应用的测试 Token')
    return
  }
  if (loading.value || tokenIsCurrent.value) { return }
  const epoch = userStore.sessionEpoch
  applying.value = true
  loading.value = true
  try {
    // 先通过测试通道核实身份。普通请求会带入当前后台会话。
    const response = await executeAuthTestRequest({ method: 'GET', path: '/api/v1/auth/me', token })
    if (disposed || epoch !== userStore.sessionEpoch || testedToken.value.trim() !== token) { return }
    record('切换会话前核验', 'GET', '/api/v1/auth/me', response)
    const envelope = response.data as { code?: number } | null
    const user = unwrapResultData(response.data)
    if (response.status !== 200 || envelope?.code !== 200 || !user.id || !user.username || !Array.isArray(user.permissions)) {
      ElMessage.warning('无法确认测试账号，已保留当前会话')
      return
    }
    userStore.setSession({ token, user })
    ElMessage.success('测试 Token 已应用为当前后台会话')
  }
  catch {
    if (!disposed && epoch === userStore.sessionEpoch) { ElMessage.warning('核验失败，已保留当前会话') }
  }
  finally {
    applying.value = false
    loading.value = false
  }
}

async function testCurrentUser() {
  const token = testedToken.value.trim()
  if (!token) {
    ElMessage.warning('请输入或先获取 JWT Token')
    return
  }
  loading.value = true
  try {
    const response = await executeAuthTestRequest({
      method: 'GET',
      path: '/api/v1/auth/me',
      token,
    })
    result.value = response
    record('当前用户', 'GET', '/api/v1/auth/me', response)
  }
  catch (error: unknown) {
    ElMessage.error((error as Error).message || '当前用户接口测试失败')
  }
  finally {
    loading.value = false
  }
}

async function testLogout() {
  const token = testedToken.value.trim()
  if (!token) {
    ElMessage.warning('请输入或先获取 JWT Token')
    return
  }
  try {
    if (tokenIsCurrent.value) {
      await actionDialog.confirm(
        '测试 Token 与当前后台会话相同。继续后当前 Token 会被撤销，需要重新登录。',
        '确认测试注销',
        { type: 'warning', confirmButtonText: '继续注销', cancelButtonText: '取消' },
      )
    }
    loading.value = true
    const response = await executeAuthTestRequest({
      method: 'POST',
      path: '/api/v1/auth/logout',
      token,
    })
    result.value = response
    record('注销', 'POST', '/api/v1/auth/logout', response)
    if (token === userStore.token?.trim() && response.status >= 200 && response.status < 300) {
      userStore.requestLogout()
    }
  }
  catch (error: unknown) {
    if (!(error instanceof ActionDialogCancelled)) {
      ElMessage.error((error as Error).message || '注销接口测试失败')
    }
  }
  finally {
    loading.value = false
  }
}

function useCurrentToken() {
  testedToken.value = userStore.token || ''
}

async function copyToken() {
  if (!testedToken.value) {
    ElMessage.warning('Token 为空')
    return
  }
  await copyText(testedToken.value, { success: 'JWT Token 已复制' })
}
</script>

<template>
  <div class="tester-grid">
    <MrrSectionCard title="用户名密码登录" description="POST /api/v1/auth/login">
      <template #actions>
        <MrrStatusTag :tone="loginSucceeded ? 'success' : 'info'" :label="loginSucceeded ? '已取得 Token' : '等待测试'" />
      </template>

      <el-form label-position="top">
        <el-form-item label="用户名">
          <el-input v-model="form.account" autocomplete="username" placeholder="例如 admin" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="输入测试账号密码"
            @keyup.enter="sendLogin"
          />
        </el-form-item>
        <div class="button-row">
          <el-button type="primary" :icon="Key" :loading="loading && !applying" @click="sendLogin">
            发送登录请求
          </el-button>
          <el-button :loading="applying" :disabled="loading || !hasToken || tokenIsCurrent" @click="applyTestSession">
            应用到当前会话
          </el-button>
        </div>
      </el-form>

      <div class="response-summary">
        <span>HTTP 状态</span>
        <MrrStatusTag :tone="responseTone(result)" :label="String(result?.status ?? '—')" />
        <span>耗时</span>
        <strong>{{ result ? `${result.durationMs} ms` : '—' }}</strong>
      </div>
      <pre class="code-panel">{{ formatJson(result?.data) || '登录响应将在这里显示' }}</pre>
    </MrrSectionCard>

    <MrrSectionCard title="JWT 查看与验证" description="本地解析不代表后端签名验证通过">
      <template #actions>
        <el-button text :disabled="loading" :icon="Refresh" @click="useCurrentToken">
          使用当前 Token
        </el-button>
      </template>

      <el-form label-position="top">
        <el-form-item label="测试 JWT Token">
          <el-input v-model="testedToken" :disabled="loading" type="textarea" :rows="4" placeholder="登录成功后自动填入，也可手动粘贴" />
        </el-form-item>
        <div class="button-row">
          <el-button :icon="View" :disabled="loading || !hasToken" @click="testCurrentUser">
            调用 /auth/me
          </el-button>
          <el-button :disabled="!hasToken" :icon="CopyDocument" @click="copyToken">
            复制
          </el-button>
          <el-button class="logout-action" type="danger" plain :disabled="loading || !hasToken" :icon="SwitchButton" @click="testLogout">
            测试注销
          </el-button>
        </div>
      </el-form>

      <el-alert v-if="decodedJwt.error" type="error" :closable="false" :title="decodedJwt.error" />
      <div v-else class="jwt-grid">
        <div>
          <span class="code-label">Header</span>
          <pre class="code-panel compact">{{ formatJson(decodedJwt.header) || '—' }}</pre>
        </div>
        <div>
          <span class="code-label">Payload</span>
          <pre class="code-panel compact">{{ formatJson(decodedJwt.payload) || '—' }}</pre>
        </div>
      </div>
    </MrrSectionCard>
  </div>
</template>

<style scoped>
.jwt-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-2);
}

.tester-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-page-gap);
}

.button-row,
.response-summary {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
}

.button-row :deep(.el-button + .el-button) {
  margin-inline-start: 0;
}

.button-row .logout-action.el-button {
  margin-inline-start: auto;
}

.response-summary span {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.button-row,
.response-summary {
  flex-wrap: wrap;
}

.response-summary {
  margin: var(--mrr-space-3) 0;
}

.code-label {
  display: block;
  margin: var(--mrr-space-3) 0 var(--mrr-space-2);
  font-size: 12px;
  font-weight: 600;
  color: var(--mrr-muted-foreground);
  text-transform: uppercase;
}

.code-panel {
  box-sizing: border-box;
  width: 100%;
  min-height: 96px;
  max-height: max(260px, 48vh);
  padding: var(--mrr-space-3);
  margin: 0;
  overflow: auto;
  font-family: var(--mrr-font-mono);
  font-size: 12px;
  line-height: 1.6;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.code-panel.compact {
  min-height: 88px;
}

@media (max-width: 900px) {
  .tester-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
