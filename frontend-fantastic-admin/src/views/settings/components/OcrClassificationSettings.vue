<script setup lang="ts">
import { ElMessage } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { getSystemSettings, saveSystemSettings } from '@/api/modules/settings'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import { getRawRequestErrorMessage } from '@/utils/request-error-message'
import ClassificationRules from './ClassificationRules.vue'

interface OcrSettingsModel {
  ocrEnabled: boolean
  ocrProfile: string
  ocrLanguages: string
  ocrMaxConcurrency: number
  ocrPageTimeoutSeconds: number
  ocrMaxOutputBytes: number
  ocrAutoProcessNewScans: boolean
  ocrLowConfidenceThreshold: number
  classificationBatchReviewThreshold: number
  classificationAutoApplyEnabled: boolean
}

const props = defineProps<{ readOnly?: boolean }>()
const defaults: OcrSettingsModel = {
  ocrEnabled: false,
  ocrProfile: '',
  ocrLanguages: 'chi_sim+eng',
  ocrMaxConcurrency: 1,
  ocrPageTimeoutSeconds: 30,
  ocrMaxOutputBytes: 4 * 1024 * 1024,
  ocrAutoProcessNewScans: false,
  ocrLowConfidenceThreshold: 0.7,
  classificationBatchReviewThreshold: 0.92,
  classificationAutoApplyEnabled: false,
}

const settings = reactive<OcrSettingsModel>({ ...defaults })
const savedSnapshot = ref('')
let originals: Record<string, string> = {}
const loading = ref(false)
/**
 * 是否已从服务器读到真实配置。读取成功前表单里只有前端默认值：
 * 这时既不能算「有未保存修改」，也不能保存，否则会用默认值覆盖服务器上的 OCR 配置。
 */
const loaded = ref(false)
const loadError = ref('')
const saving = ref(false)

function parseBoolean(value: unknown, fallback: boolean) {
  if (value === undefined || value === null || value === '') {
    return fallback
  }
  return ['true', '1', 'yes', 'on'].includes(String(value).trim().toLowerCase())
}

function parseNumber(value: unknown, fallback: number, min: number, max: number) {
  const parsed = Number(value)
  if (!Number.isFinite(parsed)) {
    return fallback
  }
  return Math.min(max, Math.max(min, parsed))
}

function serialize() {
  return {
    ocrEnabled: String(settings.ocrEnabled),
    ocrProfile: settings.ocrProfile.trim(),
    ocrLanguages: settings.ocrLanguages.trim(),
    ocrMaxConcurrency: String(Math.round(settings.ocrMaxConcurrency)),
    ocrPageTimeoutSeconds: String(Math.round(settings.ocrPageTimeoutSeconds)),
    ocrMaxOutputBytes: String(Math.round(settings.ocrMaxOutputBytes)),
    ocrAutoProcessNewScans: String(settings.ocrAutoProcessNewScans),
    ocrLowConfidenceThreshold: settings.ocrLowConfidenceThreshold.toFixed(2),
    classificationBatchReviewThreshold: settings.classificationBatchReviewThreshold.toFixed(2),
    classificationAutoApplyEnabled: String(settings.classificationAutoApplyEnabled),
  }
}

const isDirty = computed(() => loaded.value && JSON.stringify(serialize()) !== savedSnapshot.value)
const outputMegabytes = computed({
  get: () => Math.max(1, Math.round(settings.ocrMaxOutputBytes / 1024 / 1024)),
  set: value => settings.ocrMaxOutputBytes = Number(value || 1) * 1024 * 1024,
})

async function loadSettings() {
  loading.value = true
  loadError.value = ''
  try {
    const response = await getSystemSettings()
    const values = response.data || {}
    originals = { ...values }
    settings.ocrEnabled = parseBoolean(values.ocrEnabled, defaults.ocrEnabled)
    settings.ocrProfile = String(values.ocrProfile ?? defaults.ocrProfile).trim()
    settings.ocrLanguages = String(values.ocrLanguages ?? defaults.ocrLanguages).trim()
    settings.ocrMaxConcurrency = Math.round(parseNumber(values.ocrMaxConcurrency, defaults.ocrMaxConcurrency, 1, 4))
    settings.ocrPageTimeoutSeconds = Math.round(parseNumber(values.ocrPageTimeoutSeconds, defaults.ocrPageTimeoutSeconds, 5, 300))
    settings.ocrMaxOutputBytes = Math.round(parseNumber(values.ocrMaxOutputBytes, defaults.ocrMaxOutputBytes, 65536, 16777216))
    settings.ocrAutoProcessNewScans = parseBoolean(values.ocrAutoProcessNewScans, defaults.ocrAutoProcessNewScans)
    settings.classificationAutoApplyEnabled = parseBoolean(values.classificationAutoApplyEnabled, false)
    settings.ocrLowConfidenceThreshold = parseNumber(values.ocrLowConfidenceThreshold, defaults.ocrLowConfidenceThreshold, 0, 1)
    settings.classificationBatchReviewThreshold = parseNumber(
      values.classificationBatchReviewThreshold,
      defaults.classificationBatchReviewThreshold,
      0.9,
      1,
    )
    savedSnapshot.value = JSON.stringify(serialize())
    loaded.value = true
  }
  catch (error: unknown) {
    const message = getRawRequestErrorMessage(error, 'OCR 设置加载失败')
    loadError.value = message
    // 已有服务器数据时保留表单，只用轻提示；首次失败由页面内的 AppError 说明并提供重试。
    if (loaded.value) {
      ElMessage.error(message)
    }
  }
  finally {
    loading.value = false
  }
}

function validate() {
  if (settings.ocrEnabled && !settings.ocrProfile.trim()) {
    ElMessage.warning('启用 OCR 前必须填写服务端白名单配置名称')
    return false
  }
  if (!/^[\w+,-]{1,64}$/.test(settings.ocrLanguages.trim())) {
    ElMessage.warning('OCR 识别语言格式不正确')
    return false
  }
  if (settings.classificationBatchReviewThreshold < 0.9) {
    ElMessage.warning('高置信度批量确认阈值不能低于 90%')
    return false
  }
  return true
}

async function saveSettings() {
  if (saving.value || loading.value || props.readOnly) { return false }
  if (!loaded.value) {
    ElMessage.warning('OCR 设置尚未从服务器读取成功，请重新加载后再保存')
    return false
  }
  if (!validate()) {
    return false
  }
  saving.value = true
  try {
    const snapshot = serialize()
    const before = JSON.parse(savedSnapshot.value) as Record<string, string>
    const changes = Object.fromEntries(Object.entries(snapshot).filter(([key, value]) => before[key] !== value))
    const keys = new Set(Object.keys(changes))
    if (!keys.size) { return true }
    if (keys.has('ocrEnabled') || keys.has('ocrProfile')) {
      keys.add('ocrEnabled')
      keys.add('ocrProfile')
    }
    await saveSystemSettings(changes, Object.fromEntries([...keys].map(key => [key, originals[key] ?? null])))
    Object.assign(originals, changes)
    savedSnapshot.value = JSON.stringify(snapshot)
    ElMessage.success('OCR 与智能分类设置已保存')
    return true
  }
  catch (error: unknown) {
    ElMessage.error(getRawRequestErrorMessage(error, 'OCR 设置保存失败'))
    return false
  }
  finally {
    saving.value = false
  }
}

function resetSettings() {
  Object.assign(settings, defaults)
}

defineExpose({ saving, isDirty, saveSettings, loadSettings, resetSettings, loaded, loading, loadError })

onMounted(loadSettings)
</script>

<template>
  <section v-loading="loading" class="setting-section">
    <!-- 首次读取失败时不展示默认值表单，避免误以为是服务器配置（DESIGN.md §5.1）。 -->
    <AppLoading v-if="loading && !loaded" type="stats" :cols="3" />
    <AppError v-else-if="!loaded && loadError" :message="`${loadError}，表单未显示以免把默认值当作当前配置。`" retry-text="重新加载" @retry="loadSettings" />
    <template v-else-if="loaded">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="OCR 仅允许选择服务端预先配置的白名单名称，页面不会接受任意可执行程序路径或命令。"
      />

      <div class="switch-list">
        <div class="switch-row">
          <div>
            <strong>已验收类别自动归类总开关</strong>
            <p>仅对已通过独立验收的类别生效，每个历史批次仍需单独授权。关闭后停止自动改类，文字识别可以继续。</p>
          </div>
          <el-switch v-model="settings.classificationAutoApplyEnabled" :disabled="readOnly || saving" aria-label="已验收类别自动归类总开关" />
        </div>
        <div class="switch-row">
          <div>
            <strong data-settings-search-target="ocr-switches" tabindex="-1">启用本地 OCR</strong>
            <p>默认关闭。启用后才允许创建单病案 OCR 和智能分类任务。</p>
          </div>
          <el-switch v-model="settings.ocrEnabled" :disabled="readOnly || saving" aria-label="启用本地 OCR" />
        </div>
        <div class="switch-row">
          <div>
            <strong>新扫描自动 OCR</strong>
            <p>仅影响后续接入的新图片，不会启动历史图片全量识别。</p>
          </div>
          <el-switch v-model="settings.ocrAutoProcessNewScans" aria-label="新扫描自动 OCR" :disabled="readOnly || saving || !settings.ocrEnabled" />
        </div>
      </div>

      <div class="setting-group">
        <div class="group-heading">
          <strong data-settings-search-target="ocr-engine" tabindex="-1">OCR 引擎与资源限制</strong>
          <p>服务端会再次校验全部范围，避免异常配置拖垮 JVM 或 Windows 服务器。</p>
        </div>
        <el-form :disabled="readOnly || saving" class="control-grid" label-position="top" @submit.prevent>
          <el-form-item label="白名单配置名称">
            <el-input v-model="settings.ocrProfile" placeholder="例如 tesseract-local" maxlength="64" />
          </el-form-item>
          <el-form-item label="识别语言">
            <el-input v-model="settings.ocrLanguages" placeholder="chi_sim+eng" maxlength="64" />
          </el-form-item>
          <el-form-item label="最大并发">
            <el-input-number v-model="settings.ocrMaxConcurrency" :min="1" :max="4" controls-position="right" />
          </el-form-item>
          <el-form-item label="单页超时">
            <div class="number-control">
              <el-input-number v-model="settings.ocrPageTimeoutSeconds" :min="5" :max="300" controls-position="right" />
              <span>秒</span>
            </div>
          </el-form-item>
          <el-form-item label="最大输出">
            <div class="number-control">
              <el-input-number v-model="outputMegabytes" :min="1" :max="16" controls-position="right" />
              <span>MB</span>
            </div>
          </el-form-item>
        </el-form>
      </div>
      <div class="setting-group">
        <div class="group-heading">
          <strong>识别质量与批量确认</strong>
          <p>识别质量与分类确认使用独立阈值，右侧显示对应百分比。</p>
        </div>
        <el-form :disabled="readOnly || saving" class="control-grid" label-position="top" @submit.prevent>
          <el-form-item label="OCR 低质量阈值">
            <div class="number-control">
              <el-input-number v-model="settings.ocrLowConfidenceThreshold" :min="0" :max="1" :step="0.05" :precision="2" controls-position="right" />
              <span>{{ Math.round(settings.ocrLowConfidenceThreshold * 100) }}%</span>
            </div>
          </el-form-item>
          <el-form-item label="批量确认最低阈值">
            <div class="number-control">
              <el-input-number v-model="settings.classificationBatchReviewThreshold" :min="0.9" :max="1" :step="0.01" :precision="2" controls-position="right" />
              <span>{{ Math.round(settings.classificationBatchReviewThreshold * 100) }}%</span>
            </div>
          </el-form-item>
        </el-form>
      </div>

      <div class="setting-group">
        <div class="group-heading">
          <strong data-settings-search-target="ocr-rules" tabindex="-1">OCR 字典与分类规则</strong>
          <p>字典采用草稿、发布、归档版本机制；运行中的任务固定使用启动时的发布版本。</p>
        </div>
        <ClassificationRules />
      </div>
    </template>
  </section>
</template>

<style scoped>
.setting-section { display: grid; gap: var(--mrr-space-5); }

.setting-group,
.switch-list { padding: var(--mrr-space-5); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-card); }
.group-heading { margin-bottom: var(--mrr-space-4); }
.control-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-4); }
.number-control { display: flex; gap: var(--mrr-space-2); align-items: center; }
.switch-list { display: grid; gap: 0; padding-top: 0; padding-bottom: 0; }
</style>
