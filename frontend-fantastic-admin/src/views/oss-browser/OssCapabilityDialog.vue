<script setup lang="ts">
import type { OssProbeReport, OssProbeSettings } from '@/api/modules/oss-capabilities'
import { computed, onBeforeUnmount, onDeactivated, ref } from 'vue'
import { getOssProbeSettings, runOssProbe } from '@/api/modules/oss-capabilities'
import MrrDialog from '@/components/MrrDialog/index.vue'

const visible = ref(false)
const settings = ref<OssProbeSettings>()
const report = ref<OssProbeReport>()
const loading = ref(false)
const running = ref(false)
const confirmWrite = ref(false)
const error = ref('')
let generation = 0
const secure = computed(() => window.isSecureContext || ['localhost', '127.0.0.1', '::1', '[::1]'].includes(window.location.hostname))
const demoMode = import.meta.env.VITE_APP_DEMO_MODE
const labels: Record<string, string> = {
  client: '检测客户端',
  list: '连接与列表权限',
  put: '合成对象写入',
  read: '回读完整性',
  md5: '错误摘要拒绝',
  conditional: '同名防覆盖（顺序）',
  cleanup: '测试对象清理',
}
const states = {
  passed: { label: '通过', type: 'success' as const },
  failed: { label: '失败', type: 'danger' as const },
  unknown: { label: '未确认', type: 'warning' as const },
  skipped: { label: '未执行', type: 'info' as const },
}
const canWrite = computed(() => !!settings.value?.writeEnabled && secure.value && !loading.value && !running.value)
async function open() {
  if (running.value) { visible.value = true; return }
  const token = ++generation
  visible.value = true
  settings.value = undefined
  report.value = undefined
  confirmWrite.value = false
  error.value = ''
  loading.value = true
  try {
    const response = await getOssProbeSettings()
    if (token !== generation) { return }
    if (typeof response.data?.configured !== 'boolean') { throw new Error('invalid') }
    settings.value = response.data
  }
  catch { if (token === generation) { error.value = '无法读取检测配置，请关闭后重试。' } }
  finally { if (token === generation) { loading.value = false } }
}
async function run(mode: 'read' | 'write') {
  if (running.value || loading.value || !settings.value?.configured || (mode === 'write' && (!canWrite.value || !confirmWrite.value))) { return }
  const token = generation
  running.value = true
  error.value = ''
  confirmWrite.value = false
  report.value = undefined
  try {
    const response = await runOssProbe(mode)
    if (token !== generation) { return }
    if (!Array.isArray(response.data?.checks)) { throw new Error('invalid') }
    report.value = response.data
  }
  catch {
    if (token === generation) { error.value = '检测结果未确认。若为写入检测，请检查测试 Bucket 和服务日志；不要立即重复执行。' }
  }
  finally { running.value = false }
}
function close() {
  if (running.value) { return }
  generation++
  visible.value = false
  confirmWrite.value = false
}
function deactivate() {
  generation++
  visible.value = false
  confirmWrite.value = false
}
onDeactivated(deactivate)
onBeforeUnmount(deactivate)
defineExpose({ open })
</script>

<template>
  <MrrDialog
    v-model="visible" title="OSS 存储能力检测" width="min(720px, 94vw)" align-center destroy-on-close
    :closable="!running" :close-on-click-overlay="!running" :close-on-press-escape="!running" @close="close"
  >
    <div v-loading="loading" class="probe-body">
      <el-alert v-if="demoMode" title="模拟环境 · 不连接真实对象存储" type="info" :closable="false" />
      <p class="probe-note">
        仅检测后端当前已加载的连接与凭据，不读取未生效的配置，不改变迁移或存储设置。
      </p>
      <div v-if="settings" class="probe-facts">
        <span>运行配置<strong>{{ settings.configured ? '已加载' : '未配置' }}</strong></span>
        <span>配置版本<strong>{{ settings.loadedGeneration || '服务器配置' }}</strong></span>
        <span>条件写入配置<strong>{{ settings.conditionalCreate ? '已启用' : '未启用' }}</strong></span>
        <span>寻址方式<strong>{{ settings.pathStyleAccess ? 'Path style' : 'Virtual host' }}</strong></span>
      </div>
      <section class="probe-section">
        <div><h3>只读检测</h3><p>检查当前正式 Bucket 的连接、认证及受管前缀列表权限，不读取病案内容，也不写入对象。</p></div>
        <el-button :disabled="!settings?.configured || running || loading" :loading="running" @click="run('read')">
          开始只读检测
        </el-button>
      </section>
      <section class="probe-section">
        <div><h3>隔离写入检测</h3><p>在独立测试 Bucket 写入 64 KiB 合成数据，验证回读、错误摘要拒绝及顺序防覆盖；结束后仅清理本次生成的测试键。</p></div>
        <el-alert v-if="settings && !settings.writeEnabled" type="info" :closable="false" title="尚未启用独立测试 Bucket，请由部署人员配置 mrr.oss.probe.test-bucket。" />
        <el-alert v-else-if="settings?.writeEnabled && !secure" type="warning" :closable="false" title="写入检测需要 HTTPS 或本机访问。" />
        <el-checkbox v-if="settings?.writeEnabled" v-model="confirmWrite" :disabled="!canWrite">
          确认测试 Bucket 专用且允许创建、删除合成对象
        </el-checkbox>
        <el-button type="primary" :disabled="!canWrite || !confirmWrite" @click="run('write')">
          开始隔离写入检测
        </el-button>
        <p class="probe-note">
          防覆盖仅为顺序请求验证，不代表并发安全；不自动启用条件写入或并发迁移。版本历史由测试 Bucket 的生命周期策略处理。
        </p>
      </section>
      <el-alert v-if="running" title="正在检测，单次请求有超时限制；请勿重复启动。" type="info" :closable="false" />
      <el-alert v-if="error" :title="error" type="warning" :closable="false" />
      <section v-if="report" class="probe-section" aria-live="polite">
        <div class="probe-result-heading">
          <h3>检测结果</h3><small>{{ new Date(report.checkedAt).toLocaleString('zh-CN') }}</small>
        </div>
        <div v-for="check in report.checks" :key="check.id" class="probe-check">
          <div><strong>{{ labels[check.id] || check.id }}</strong><p>{{ check.message }}</p></div>
          <div class="probe-check-state">
            <el-tag :type="states[check.status]?.type || 'info'" size="small">
              {{ states[check.status]?.label || '未确认' }}
            </el-tag><small>{{ check.status === 'skipped' ? '—' : `${check.elapsedMs} ms` }}</small>
          </div>
        </div>
        <p v-if="report.probePrefix" class="probe-note">
          测试前缀：<code>{{ report.probePrefix }}</code>
        </p>
        <el-alert v-if="['unconfirmed', 'unknown'].includes(report.cleanup)" type="warning" :closable="false" title="测试对象清理未确认，请运维检查专用测试 Bucket。" />
      </section>
    </div>
    <template #footer>
      <el-button :disabled="running" @click="close">
        关闭
      </el-button>
    </template>
  </MrrDialog>
</template>

<style scoped>
.probe-body { display: grid; gap: var(--mrr-space-4, 16px); }

.probe-note,
.probe-section p { margin: 0; font-size: 12px; line-height: 1.65; color: var(--el-text-color-secondary); overflow-wrap: anywhere; }
.probe-facts { display: grid; grid-template-columns: repeat(auto-fit, minmax(130px, 1fr)); gap: var(--mrr-space-3, 12px); }
.probe-facts span { display: grid; gap: 4px; font-size: 12px; color: var(--el-text-color-secondary); }
.probe-facts strong { font-size: 14px; font-weight: 500; color: var(--el-text-color-primary); }
.probe-section { display: flex; flex-direction: column; gap: var(--mrr-space-3, 12px); align-items: flex-start; padding-top: var(--mrr-space-4, 16px); border-top: 1px solid var(--el-border-color-lighter); }
.probe-section h3 { margin: 0 0 4px; font-size: 14px; font-weight: 600; }
.probe-section :deep(.el-checkbox) { align-items: flex-start; height: auto; white-space: normal; }
.probe-section :deep(.el-checkbox__label) { line-height: 1.5; white-space: normal; }

.probe-result-heading,
.probe-check { display: flex; gap: 12px; align-items: flex-start; justify-content: space-between; width: 100%; }

.probe-result-heading small,
.probe-check small { font-size: 12px; font-variant-numeric: tabular-nums; color: var(--el-text-color-secondary); }
.probe-check { padding-block: 8px; border-bottom: 1px solid var(--el-border-color-lighter); }
.probe-check strong { font-size: 13px; font-weight: 500; }
.probe-check-state { display: grid; flex-shrink: 0; gap: 4px; justify-items: end; }
</style>
