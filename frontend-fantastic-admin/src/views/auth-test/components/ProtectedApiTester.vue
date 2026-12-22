<script setup lang="ts">
import type { Method } from 'axios'
import type { AuthTestHistoryEvent } from '../types'
import type { AuthTestResult } from '@/api/modules/auth-test'
import { ElMessage } from 'element-plus'
import { Network as Connection } from 'lucide-vue-next'
import { reactive, ref } from 'vue'
import { executeAuthTestRequest } from '@/api/modules/auth-test'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { useUserStore } from '@/store/modules/user'

const emit = defineEmits<{
  record: [event: AuthTestHistoryEvent]
}>()

const userStore = useUserStore()
const loading = ref(false)
const result = ref<AuthTestResult | null>(null)
const request = reactive({
  method: 'GET' as Method,
  path: '/api/v1/auth/me',
  useToken: true,
  token: userStore.token || '',
  headersText: '{\n  "Accept": "application/json"\n}',
  bodyText: '',
})

function parseJsonObject(value: string, label: string): Record<string, string> {
  if (!value.trim()) {
    return {}
  }
  let parsed: unknown
  try {
    parsed = JSON.parse(value)
  }
  catch {
    throw new Error(`${label}不是有效 JSON`)
  }
  if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') {
    throw new Error(`${label}必须是 JSON 对象`)
  }
  return Object.fromEntries(
    Object.entries(parsed as Record<string, unknown>).map(([key, item]) => [key, String(item)]),
  )
}

function parseJsonBody(value: string): unknown {
  if (!value.trim()) {
    return undefined
  }
  try {
    return JSON.parse(value)
  }
  catch {
    throw new Error('请求体不是有效 JSON')
  }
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
  if (value.status >= 200 && value.status < 300) {
    return 'success'
  }
  if ([401, 403].includes(value.status)) {
    return 'warning'
  }
  return 'danger'
}

async function sendRequest() {
  if (loading.value) { return }
  const { method, path } = request
  result.value = null
  loading.value = true
  try {
    const response = await executeAuthTestRequest({
      method,
      path,
      token: request.useToken ? request.token : '',
      headers: parseJsonObject(request.headersText, '请求头'),
      body: parseJsonBody(request.bodyText),
    })
    result.value = response
    emit('record', {
      name: '自定义请求',
      method: String(method),
      path,
      status: response.status,
      durationMs: response.durationMs,
    })
  }
  catch (error: unknown) {
    ElMessage.error((error as Error).message || '自定义请求失败')
  }
  finally {
    loading.value = false
  }
}

function useCurrentToken() {
  request.token = userStore.token || ''
  request.useToken = true
}
</script>

<template>
  <div class="tester-grid">
    <MrrSectionCard title="自定义当前后端请求" description="故意测试 401/403 不会触发后台全局退出">
      <el-form label-position="top">
        <div class="method-grid">
          <el-form-item label="方法">
            <el-select v-model="request.method">
              <el-option v-for="method in ['GET', 'POST', 'PUT', 'PATCH', 'DELETE']" :key="method" :label="method" :value="method" />
            </el-select>
          </el-form-item>
          <el-form-item label="接口路径">
            <el-input v-model="request.path" placeholder="/api/v1/auth/me" />
          </el-form-item>
        </div>
        <div class="token-options">
          <el-checkbox v-model="request.useToken">
            添加 Authorization: Bearer Token
          </el-checkbox>
          <el-button text type="primary" :disabled="loading" @click="useCurrentToken">
            使用当前 Token
          </el-button>
        </div>
        <el-form-item v-if="request.useToken" label="Bearer Token">
          <el-input v-model="request.token" type="textarea" :rows="3" />
        </el-form-item>
        <el-form-item label="附加请求头 JSON">
          <el-input v-model="request.headersText" type="textarea" :rows="4" />
        </el-form-item>
        <el-form-item label="请求体 JSON">
          <el-input v-model="request.bodyText" type="textarea" :rows="7" placeholder="GET 请求可以留空" />
        </el-form-item>
        <div class="send-actions">
          <el-button type="primary" :icon="Connection" :loading="loading" @click="sendRequest">
            发送请求
          </el-button>
        </div>
      </el-form>
    </MrrSectionCard>

    <MrrSectionCard title="接口响应">
      <template #actions>
        <MrrStatusTag :tone="responseTone(result)" :label="String(result?.status ?? '未发送')" />
      </template>
      <div class="response-summary">
        <span>状态文本</span>
        <strong>{{ result?.statusText || '—' }}</strong>
        <span>耗时</span>
        <strong>{{ result ? `${result.durationMs} ms` : '—' }}</strong>
      </div>
      <span class="code-label">Response Headers</span>
      <pre class="code-panel compact">{{ formatJson(result?.headers) || '—' }}</pre>
      <span class="code-label">Response Body</span>
      <pre class="code-panel response-body">{{ formatJson(result?.data) || '响应将在这里显示' }}</pre>
    </MrrSectionCard>
  </div>
</template>

<style scoped>
.token-options,
.send-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: flex-end;
}

.token-options {
  justify-content: space-between;
  margin-bottom: var(--mrr-space-3);
}

.token-options :deep(.el-checkbox) {
  height: auto;
  margin: 0;
  white-space: normal;
}

.tester-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-page-gap);
}

.method-grid {
  display: grid;
  grid-template-columns: 130px minmax(0, 1fr);
  gap: var(--mrr-space-3);
}

.response-summary {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
}

.response-summary span {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.response-summary {
  flex-wrap: wrap;
  margin-bottom: var(--mrr-space-3);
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

.code-panel.response-body {
  min-height: 220px;
}

@media (max-width: 900px) {
  .tester-grid,
  .method-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
