<script setup lang="ts">
import type { OssCredentialStatus } from '@/api/modules/oss-credentials'
import { isAxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import { computed, onBeforeUnmount, onDeactivated, reactive, ref, watch } from 'vue'
import { getBackendRestartStatus, requestBackendRestart } from '@/api/modules/backend-restart'
import { getOssCredentialStatus, resetOssStorageDemo, saveOssCredentials } from '@/api/modules/oss-credentials'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { useUserStore } from '@/store/modules/user'
import { databaseCheckDrainMessage } from '@/utils/database-check-drain'

const user = useUserStore()
const demoMode = import.meta.env.VITE_APP_DEMO_MODE
const visible = ref(false)
const loading = ref(false)
const saving = ref(false)
const failed = ref(false)
const status = ref<OssCredentialStatus>()
const form = reactive({ endpoint: '', bucket: '', region: '', pathStyleAccess: true, accessKeyId: '', accessKeySecret: '', currentPassword: '' })
const restartAvailable = ref(false)
const checkPhase = ref<string>()
const restartPhase = ref<'idle' | 'confirm' | 'waiting' | 'timeout'>('idle')
const restartPassword = ref('')
const restartMessage = ref('')
let requestGeneration = 0
const secure = computed(() => window.isSecureContext || ['localhost', '127.0.0.1', '::1', '[::1]'].includes(window.location.hostname))
const restartBusy = computed(() => restartPhase.value === 'waiting')
const disabled = computed(() => !visible.value || !status.value?.enabled || !secure.value || saving.value || restartPhase.value !== 'idle')
async function readRestartAvailability() {
  const generation = requestGeneration
  try {
    const response = await getBackendRestartStatus()
    if (generation === requestGeneration) {
      checkPhase.value = response.data?.databaseCheck
      restartAvailable.value = response.data?.available === true && response.data.restarting === false && checkPhase.value === 'IDLE'
      if (response.data?.restarting) {
        restartPhase.value = 'timeout'
        restartMessage.value = '已有重启请求，不能重复提交，请核对服务状态。'
      }
    }
  }
  catch {
    if (generation === requestGeneration) {
      checkPhase.value = undefined
      restartAvailable.value = false
    }
  }
}
const targetDisabled = computed(() => disabled.value || !!status.value?.targetLocked)

function reset() {
  form.accessKeyId = ''
  form.accessKeySecret = ''
  form.currentPassword = ''
}

async function open() {
  const generation = ++requestGeneration
  reset()
  Object.assign(form, { endpoint: '', bucket: '', region: '', pathStyleAccess: true })
  status.value = undefined
  checkPhase.value = undefined
  restartAvailable.value = false
  restartPhase.value = 'idle'
  restartPassword.value = ''
  restartMessage.value = ''
  failed.value = false
  visible.value = true
  loading.value = true
  try {
    const response = await getOssCredentialStatus()
    if (!response.data || typeof response.data.enabled !== 'boolean' || typeof response.data.saved !== 'boolean' || typeof response.data.pendingRestart !== 'boolean') {
      throw new Error('invalid status')
    }
    if (generation !== requestGeneration || !visible.value) { return }
    status.value = response.data
    Object.assign(form, response.data.target ?? { endpoint: '', bucket: '', region: '' })
    if (response.data.pendingRestart) { void readRestartAvailability() }
  }
  catch { if (generation === requestGeneration) { failed.value = true } }
  finally { if (generation === requestGeneration) { loading.value = false } }
}

async function submit() {
  if (disabled.value) { return }
  if (!status.value?.targetLocked && (!form.endpoint.trim() || !form.bucket.trim() || !form.region.trim())) {
    ElMessage.warning('请填写连接地址、Bucket 和区域')
    return
  }
  if (!form.accessKeyId || !form.accessKeySecret || !form.currentPassword) {
    ElMessage.warning('请填写 AccessKey ID、Secret 和当前管理员密码')
    return
  }
  if (demoMode && (form.accessKeyId !== 'synthetic-id' || form.accessKeySecret !== 'synthetic-secret' || form.currentPassword !== 'synthetic-password')) {
    ElMessage.warning('演示仅接受示例凭据，请勿输入真实密钥')
    reset()
    return
  }
  const generation = requestGeneration
  saving.value = true
  try {
    const { endpoint, bucket, region, pathStyleAccess, ...credentials } = form
    await saveOssCredentials(status.value?.targetLocked ? credentials : { endpoint, bucket, region, pathStyleAccess, ...credentials })
    if (generation !== requestGeneration || !visible.value) { return }
    status.value = { ...status.value!, enabled: true, saved: true, pendingRestart: true, targetLocked: true, target: { endpoint: form.endpoint, bucket: form.bucket, region: form.region, pathStyleAccess: form.pathStyleAccess } }
    ElMessage.success('凭据已保存，重启服务后生效')
    void readRestartAvailability()
  }
  catch {
    if (generation === requestGeneration && visible.value) {
      ElMessage.error('未确认保存结果，请核对配置状态、权限和管理员密码后再操作')
    }
  }
  finally {
    if (generation === requestGeneration) {
      reset()
      saving.value = false
    }
  }
}

async function restart() {
  if (!visible.value || saving.value || !status.value?.pendingRestart || !secure.value || !restartAvailable.value || restartPhase.value !== 'confirm' || !restartPassword.value) { return }
  if (demoMode && restartPassword.value !== 'synthetic-password') {
    restartPassword.value = ''
    ElMessage.warning('演示仅接受 synthetic-password')
    return
  }
  const generation = requestGeneration
  restartPhase.value = 'waiting'
  restartMessage.value = '正在提交重启申请…'
  let oldBootId: string
  try {
    const before = await getBackendRestartStatus()
    if (generation !== requestGeneration || !visible.value) { return }
    checkPhase.value = before.data?.databaseCheck
    if (checkPhase.value !== 'IDLE' || before.data?.available !== true || before.data.restarting !== false || typeof before.data.bootId !== 'string' || !before.data.bootId.trim()) { throw new Error('restart unavailable') }
    oldBootId = before.data.bootId
  }
  catch {
    if (generation !== requestGeneration || !visible.value) { return }
    restartPassword.value = ''
    restartPhase.value = 'idle'
    restartAvailable.value = false
    if (checkPhase.value === 'IDLE') { checkPhase.value = undefined }
    ElMessage.error('无法确认当前服务状态，未发送重启请求')
    return
  }
  if (generation !== requestGeneration || !visible.value) { return }
  try {
    await requestBackendRestart(restartPassword.value)
    if (generation !== requestGeneration || !visible.value) { return }
    restartMessage.value = '重启申请已提交，正在检查新服务是否恢复…'
  }
  catch (error) {
    if (generation !== requestGeneration || !visible.value) { return }
    const code = isAxiosError(error)
      ? error.response?.data?.code
      : (error as { code?: number } | undefined)?.code
    if ([400, 401, 403, 409, 429].includes(Number(code))) {
      restartPhase.value = 'idle'
      ElMessage.warning('本次重启申请被拒绝，请检查密码、权限、活动任务或已有重启请求。')
      void readRestartAvailability()
      return
    }
    // A lost HTTP response or 5xx is not proof that the task was not dispatched.
    restartMessage.value = '重启申请结果暂未确认，正在核对服务状态；不会自动重复提交。'
  }
  finally {
    if (generation === requestGeneration) { restartPassword.value = '' }
  }
  const deadline = Date.now() + 180000
  while (Date.now() < deadline) {
    if (generation !== requestGeneration || !visible.value) { return }
    await new Promise(resolve => window.setTimeout(resolve, 2000))
    if (generation !== requestGeneration || !visible.value) { return }
    try {
      const current = await getBackendRestartStatus()
      if (generation !== requestGeneration || !visible.value) { return }
      if (typeof current.data?.bootId === 'string' && current.data.bootId.trim() && current.data.bootId !== oldBootId && current.data.restarting === false) {
        const config = await getOssCredentialStatus({ retry: false, timeout: 4000, skipResponseMetrics: true })
        if (generation !== requestGeneration || !visible.value) { return }
        if (config.data?.enabled === true && config.data.saved === true && config.data.pendingRestart === false) {
          status.value = config.data
          restartPhase.value = 'idle'
          restartMessage.value = '后端已恢复，新配置已加载。'
          ElMessage.success(restartMessage.value)
          return
        }
        restartMessage.value = '后端已恢复，但无法确认配置生效，请联系管理员。'
        restartPhase.value = 'timeout'
        return
      }
    }
    catch { /* expected while gateway/backend is unavailable */ }
  }
  if (generation === requestGeneration && visible.value) {
    restartPhase.value = 'timeout'
    restartMessage.value = '尚未确认服务恢复，请联系运维检查；不要重复触发重启。'
  }
}
function close() {
  requestGeneration++
  loading.value = false
  saving.value = false
  status.value = undefined
  checkPhase.value = undefined
  restartAvailable.value = false
  restartPhase.value = 'idle'
  restartMessage.value = ''
  restartPassword.value = ''
  reset()
  visible.value = false
}

async function resetDemo() {
  if (!demoMode || saving.value || loading.value || restartPhase.value !== 'idle') { return }
  const generation = requestGeneration
  loading.value = true
  try {
    await resetOssStorageDemo()
    if (generation === requestGeneration && visible.value) { await open() }
  }
  catch {
    if (generation !== requestGeneration || !visible.value) { return }
    loading.value = false
    ElMessage.error('演示配置重置失败')
  }
}

function fillDemo() {
  Object.assign(form, { accessKeyId: 'synthetic-id', accessKeySecret: 'synthetic-secret', currentPassword: 'synthetic-password' })
}

watch(() => user.sessionEpoch, close, { flush: 'sync' })
onDeactivated(close)
onBeforeUnmount(close)
defineExpose({ open })
</script>

<template>
  <MrrDialog v-model="visible" align-center title="配置 OSS 存储" width="min(640px, 94vw)" destroy-on-close :close-on-click-overlay="!saving && !restartBusy" :close-on-press-escape="!saving && !restartBusy" :closable="!saving && !restartBusy" @close="close">
    <div v-if="loading" role="status">
      正在读取存储配置…
    </div>
    <div v-else-if="failed" class="oss-config-stack">
      <el-alert title="无法读取 OSS 配置，请稍后重试。" type="error" :closable="false" />
      <el-button @click="open">
        重新读取
      </el-button>
    </div>
    <div v-else-if="status" class="oss-config-stack">
      <div v-if="!secure || !status.enabled || status.pendingRestart" class="oss-config-notices">
        <el-alert v-if="!secure" title="请使用 HTTPS 或本机地址配置凭据。" type="warning" :closable="false" />
        <el-alert v-else-if="!status.enabled" title="服务器尚未启用 OSS 凭据管理，请先配置凭据保护密钥。" type="warning" :closable="false" />
        <el-alert v-if="status.pendingRestart" title="凭据已保存，重启服务后生效。" type="success" :closable="false" />
        <p v-if="status.pendingRestart && !restartAvailable && restartPhase === 'idle'" class="oss-section-hint">
          {{ checkPhase === 'IDLE' ? '网页重启不可用，请联系运维人员。' : databaseCheckDrainMessage(checkPhase) }}
          <el-button link type="primary" @click="readRestartAvailability">
            重新核对
          </el-button>
        </p>
      </div>
      <div v-if="demoMode" class="oss-demo-note">
        <span>模拟环境 · 请勿输入真实凭据</span>
        <div class="oss-demo-actions">
          <el-button link type="primary" :disabled="disabled" @click="fillDemo">
            填入演示凭据
          </el-button>
          <el-button v-if="status.targetLocked" link :disabled="saving || restartPhase !== 'idle'" @click="resetDemo">
            重置演示配置
          </el-button>
        </div>
      </div>
      <section v-if="restartPhase !== 'idle'" class="oss-config-section" aria-live="polite">
        <div class="oss-section-heading">
          <h3>{{ restartPhase === 'confirm' ? '确认重启后端' : '服务重启状态' }}</h3>
          <p v-if="restartPhase === 'confirm'">
            后端请求将短暂中断；如有正在执行的写请求或后台任务，系统会拒绝重启。
          </p>
          <p v-else>
            {{ restartMessage }}
          </p>
        </div>
        <el-form v-if="restartPhase === 'confirm'" label-position="top" @submit.prevent="restart">
          <el-form-item label="重启确认密码">
            <el-input v-model="restartPassword" type="password" autocomplete="current-password" maxlength="512" />
          </el-form-item>
        </el-form>
        <el-progress v-else-if="restartBusy" :percentage="100" :indeterminate="true" :show-text="false" />
      </section>
      <el-form v-else id="oss-storage-config-form" label-position="top" class="oss-config-form" @submit.prevent="submit">
        <section class="oss-config-section">
          <div class="oss-section-heading">
            <h3>存储目标</h3>
            <p>{{ status?.targetLocked ? '存储目标已绑定；切换目标需单独迁移。' : '填写对象存储服务的连接信息；连接地址须在服务器允许列表内。' }}</p>
          </div>
          <el-form-item label="连接地址（Endpoint）">
            <el-input v-model="form.endpoint" placeholder="https://oss.hospital.example:9443" maxlength="512" :disabled="targetDisabled" />
          </el-form-item>
          <div class="oss-field-grid">
            <el-form-item label="Bucket">
              <el-input v-model="form.bucket" placeholder="存储桶名称" maxlength="63" :disabled="targetDisabled" />
            </el-form-item>
            <el-form-item label="区域（Region）">
              <el-input v-model="form.region" placeholder="us-east-1" maxlength="64" :disabled="targetDisabled" />
            </el-form-item>
          </div>
          <el-form-item label="寻址方式">
            <el-select v-model="form.pathStyleAccess" :disabled="targetDisabled">
              <el-option label="Path style（内网 IP / 端口常用）" :value="true" />
              <el-option label="Virtual host（Bucket 子域名）" :value="false" />
            </el-select>
          </el-form-item>
          <p class="oss-field-note">
            HTTP 仅在服务端明确允许时使用，建议 HTTPS。私有 CA 由服务器 JVM 信任库管理，不关闭证书验证。
          </p>
        </section>
        <section class="oss-config-section">
          <div class="oss-section-heading">
            <h3>访问凭据</h3>
            <p>{{ status?.saved ? '已保存凭据。更新时需重新填写，不会回显原值。' : '密钥加密保存，保存后不显示原值。' }}</p>
          </div>
          <el-form-item label="AccessKey ID">
            <el-input v-model="form.accessKeyId" type="password" autocomplete="off" maxlength="512" :disabled="disabled" />
          </el-form-item>
          <el-form-item label="AccessKey Secret">
            <el-input v-model="form.accessKeySecret" type="password" autocomplete="off" maxlength="512" :disabled="disabled" />
          </el-form-item>
        </section>
        <section class="oss-config-section">
          <div class="oss-section-heading">
            <h3>安全确认</h3>
            <p>保存配置需重新验证管理员身份，重启服务后生效。</p>
          </div>
          <el-form-item label="当前管理员密码">
            <el-input v-model="form.currentPassword" type="password" autocomplete="current-password" maxlength="512" :disabled="disabled" />
          </el-form-item>
        </section>
      </el-form>
    </div>
    <template #footer>
      <div class="oss-config-footer">
        <template v-if="restartPhase === 'confirm'">
          <el-button @click="restartPassword = ''; restartPhase = 'idle'">
            取消重启
          </el-button>
          <el-button type="danger" :disabled="!restartPassword" @click="restart">
            确认重启
          </el-button>
        </template>
        <template v-else-if="restartPhase === 'waiting'">
          <el-button :loading="true" disabled>
            等待服务恢复
          </el-button>
        </template>
        <template v-else-if="restartPhase === 'timeout'">
          <el-button @click="close">
            关闭
          </el-button>
        </template>
        <template v-else>
          <el-button :disabled="saving" @click="close">
            取消
          </el-button>
          <el-button v-if="status?.pendingRestart && restartAvailable" :disabled="saving || !secure" @click="restartPhase = 'confirm'">
            重启后端
          </el-button>
          <el-button native-type="submit" form="oss-storage-config-form" type="primary" :loading="saving" :disabled="disabled || loading || failed">
            保存配置
          </el-button>
        </template>
      </div>
    </template>
  </MrrDialog>
</template>

<style scoped>
.oss-field-note { margin: 0; font-size: 12px; line-height: 1.6; color: var(--el-text-color-secondary); }

.oss-config-stack,
.oss-config-form { display: flex; flex-direction: column; gap: var(--mrr-space-5, 20px); }
.oss-config-notices { display: flex; flex-direction: column; gap: var(--mrr-space-3, 12px); }
.oss-demo-note { display: flex; flex-wrap: wrap; gap: var(--mrr-space-2, 8px); align-items: center; justify-content: space-between; font-size: 12px; color: var(--mrr-muted-foreground); }
.oss-demo-actions { display: flex; gap: var(--mrr-space-2, 8px); align-items: center; }
.oss-demo-actions :deep(.el-button + .el-button) { margin-left: 0; }
.oss-config-section { display: flex; flex-direction: column; gap: var(--mrr-space-3, 12px); min-width: 0; }
.oss-config-section + .oss-config-section { padding-top: var(--mrr-space-5, 20px); border-top: 1px solid var(--el-border-color-lighter); }
.oss-section-heading { display: flex; flex-direction: column; gap: var(--mrr-space-1, 4px); }
.oss-section-heading h3 { margin: 0; font-size: 14px; font-weight: 600; }
.oss-section-heading p { margin: 0; font-size: 12px; line-height: 1.5; color: var(--mrr-muted-foreground); }
.oss-config-form :deep(.el-form-item) { min-width: 0; margin-bottom: 0; }
.oss-field-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: var(--mrr-space-4, 16px); }
.oss-section-hint { margin: 0; font-size: 12px; line-height: 1.5; color: var(--mrr-muted-foreground); }
.oss-config-footer { display: flex; gap: var(--mrr-space-2, 8px); justify-content: flex-end; }
.oss-config-footer :deep(.el-button + .el-button) { margin-left: 0; }

@media (max-width: 520px) { .oss-field-grid { grid-template-columns: minmax(0, 1fr); } }
</style>
