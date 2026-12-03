<script setup lang="ts">
import type { OssCredentialStatus } from '@/api/modules/oss-credentials'
import { ElMessage } from 'element-plus'
import { computed, onBeforeUnmount, onDeactivated, reactive, ref } from 'vue'
import { getOssCredentialStatus, saveOssCredentials } from '@/api/modules/oss-credentials'

const visible = ref(false)
const loading = ref(false)
const saving = ref(false)
const failed = ref(false)
const status = ref<OssCredentialStatus>()
const form = reactive({ accessKeyId: '', accessKeySecret: '', currentPassword: '' })
const secure = computed(() => window.isSecureContext || ['localhost', '127.0.0.1', '::1', '[::1]'].includes(window.location.hostname))

function reset() {
  form.accessKeyId = ''
  form.accessKeySecret = ''
  form.currentPassword = ''
}

async function open() {
  reset()
  status.value = undefined
  failed.value = false
  visible.value = true
  loading.value = true
  try {
    const response = await getOssCredentialStatus()
    if (!response.data || typeof response.data.enabled !== 'boolean' || typeof response.data.saved !== 'boolean' || typeof response.data.pendingRestart !== 'boolean') {
      throw new Error('invalid status')
    }
    status.value = response.data
  }
  catch { failed.value = true }
  finally { loading.value = false }
}

async function submit() {
  if (saving.value || !secure.value || !status.value?.enabled) { return }
  if (!form.accessKeyId || !form.accessKeySecret || !form.currentPassword) {
    ElMessage.warning('请填写 AccessKey ID、Secret 和当前管理员密码')
    return
  }
  saving.value = true
  try {
    await saveOssCredentials({ ...form })
    status.value = { enabled: true, saved: true, pendingRestart: true }
    ElMessage.success('凭据已保存，重启服务后生效')
  }
  catch { ElMessage.error('保存失败，请检查权限、管理员密码、服务器配置及系统是否处于只读模式') }
  finally { reset(); saving.value = false }
}

onDeactivated(reset)
onBeforeUnmount(reset)
defineExpose({ open })
</script>

<template>
  <el-dialog v-model="visible" title="配置 OSS 凭据" width="min(560px, 94vw)" destroy-on-close @closed="reset">
    <div v-if="loading" role="status">
      正在读取配置状态…
    </div>
    <el-alert v-else-if="failed" title="无法读取 OSS 凭据配置状态，请稍后重试。" type="error" :closable="false" />
    <template v-else-if="status">
      <el-alert v-if="!secure" title="请使用 HTTPS 或本机地址配置凭据。" type="warning" :closable="false" />
      <el-alert v-else-if="!status.enabled" title="服务器尚未启用 OSS 凭据管理，请先配置凭据保护密钥。" type="warning" :closable="false" />
      <el-alert v-else :title="status.pendingRestart ? '凭据已保存，重启服务后生效。' : status.saved ? '已保存凭据；原值不会显示。' : '尚未通过此入口保存凭据。'" type="info" :closable="false" />
      <p class="oss-credential-hint">
        输入新的 AccessKey ID 和 Secret。保存后不会显示原值；连接地址、Bucket 和区域仍由服务器配置。
      </p>
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="AccessKey ID">
          <el-input v-model="form.accessKeyId" type="password" autocomplete="off" maxlength="512" :disabled="!status.enabled || !secure || saving" />
        </el-form-item>
        <el-form-item label="AccessKey Secret">
          <el-input v-model="form.accessKeySecret" type="password" autocomplete="off" maxlength="512" :disabled="!status.enabled || !secure || saving" />
        </el-form-item>
        <el-form-item label="当前管理员密码">
          <el-input v-model="form.currentPassword" type="password" autocomplete="current-password" maxlength="512" :disabled="!status.enabled || !secure || saving" />
        </el-form-item>
        <el-button native-type="submit" type="primary" :loading="saving" :disabled="!status.enabled || !secure">
          保存凭据
        </el-button>
      </el-form>
    </template>
  </el-dialog>
</template>

<style scoped>
.oss-credential-hint { margin: var(--mrr-space-4) 0; line-height: 1.6; color: var(--mrr-muted-foreground); }
</style>
