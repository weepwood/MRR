<script setup lang="ts">
/* eslint-disable antfu/if-newline, curly, vue/singleline-html-element-content-newline */
import { ElMessage } from 'element-plus'
import apiUser from '@/api/modules/user'
import { useConfirmedLogout } from '@/composables/useConfirmedLogout'
import ColorScheme from '@/layouts/components/Topbar/Toolbar/ColorScheme/index.vue'
import { getRawRequestErrorMessage } from '@/utils/request-error-message'

defineOptions({ name: 'PasswordChangeRequired' })

const userStore = useUserStore()
const { confirmLogout, logoutPending } = useConfirmedLogout()
const loading = ref(false)
const showCurrentPassword = ref(false)
const showNewPassword = ref(false)
const formRef = ref()
const form = reactive({ currentPassword: '', newPassword: '', confirmPassword: '' })

const rules = {
  currentPassword: [{ required: true, message: '请输入当前使用的初始密码', trigger: 'blur' }],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 6, max: 64, message: '新密码长度应为 6 到 64 位', trigger: 'blur' },
  ],
  confirmPassword: [
    { required: true, message: '请再次输入新密码', trigger: 'blur' },
    {
      validator: (_rule: unknown, value: string, callback: (error?: Error) => void) => {
        callback(value === form.newPassword ? undefined : new Error('两次输入的新密码不一致'))
      },
      trigger: ['blur', 'change'],
    },
  ],
}

const passwordStrength = computed(() => {
  const value = form.newPassword
  let score = 0
  if (value.length >= 6) score += 1
  if (value.length >= 10) score += 1
  if (value.length >= 14) score += 1
  if (/[a-z]/.test(value) && /[A-Z]/.test(value)) score += 1
  if (/\d/.test(value) && /[^\w\s]/.test(value)) score += 1
  if (value.length >= 12 && score >= 4) return { label: '较强', type: 'success' as const, percent: 100 }
  if (score >= 2) return { label: '一般', type: 'warning' as const, percent: 58 }
  return { label: '较弱', type: 'exception' as const, percent: value ? 28 : 0 }
})

async function submit() {
  await formRef.value?.validate()
  if (form.currentPassword === form.newPassword) {
    ElMessage.warning('新密码不能与当前密码相同')
    return
  }

  loading.value = true
  try {
    await apiUser.requiredPasswordChange({ ...form })
    ElMessage.success('密码修改成功，请使用新密码重新登录')
    await userStore.requestLogout()
  }
  catch (error) {
    ElMessage.error(getRawRequestErrorMessage(error, '密码修改失败'))
  }
  finally {
    loading.value = false
  }
}
</script>

<template>
  <main class="password-page">
    <header class="page-toolbar">
      <div class="environment-badge"><span class="status-dot" />MRR Credential Setup</div>
      <ColorScheme />
    </header>

    <section class="password-card" aria-labelledby="password-change-title">
      <div class="security-mark"><FaIcon name="i-lucide:shield-ellipsis" /></div>
      <div class="card-heading">
        <span>Required security action</span>
        <h1 id="password-change-title">首次登录，请设置新密码</h1>
        <p>
          账号 <strong>{{ userStore.profile.username || userStore.account }}</strong>
          当前使用初始密码或管理员重置后的临时密码。完成修改前无法访问病案、患者和系统管理功能。
        </p>
      </div>

      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="当前密码仅用于完成本次身份确认；修改成功后当前登录状态会立即失效。"
      />

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" class="password-form">
        <el-form-item label="当前初始密码" prop="currentPassword">
          <el-input
            v-model="form.currentPassword"
            :type="showCurrentPassword ? 'text' : 'password'"
            autocomplete="current-password"
            placeholder="输入当前使用的初始密码"
          >
            <template #suffix>
              <button type="button" class="visibility-button" :aria-label="showCurrentPassword ? '隐藏当前初始密码' : '显示当前初始密码'" @click="showCurrentPassword = !showCurrentPassword">
                <FaIcon :name="showCurrentPassword ? 'i-lucide:eye-off' : 'i-lucide:eye'" />
              </button>
            </template>
          </el-input>
        </el-form-item>

        <el-form-item label="新密码" prop="newPassword">
          <el-input
            v-model="form.newPassword"
            :type="showNewPassword ? 'text' : 'password'"
            autocomplete="new-password"
            placeholder="至少 6 位，建议使用更长的易记口令"
          >
            <template #suffix>
              <button type="button" class="visibility-button" :aria-label="showNewPassword ? '隐藏新密码' : '显示新密码'" @click="showNewPassword = !showNewPassword">
                <FaIcon :name="showNewPassword ? 'i-lucide:eye-off' : 'i-lucide:eye'" />
              </button>
            </template>
          </el-input>
          <div class="strength-row">
            <el-progress :percentage="passwordStrength.percent" :show-text="false" :status="passwordStrength.type" />
            <span>密码强度：{{ passwordStrength.label }}</span>
          </div>
        </el-form-item>

        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input
            v-model="form.confirmPassword"
            type="password"
            autocomplete="new-password"
            placeholder="再次输入新密码"
            @keyup.enter="submit"
          />
        </el-form-item>
      </el-form>

      <div class="password-rules">
        <strong>密码要求</strong>
        <span>长度 6–64 位；不能与当前密码相同；建议使用多个无关词语组成更长的口令。</span>
      </div>

      <div class="card-actions">
        <el-button :disabled="logoutPending" @click="confirmLogout()">退出登录</el-button>
        <el-button type="primary" :loading="loading" @click="submit">保存新密码并重新登录</el-button>
      </div>
    </section>
  </main>
</template>

<style scoped>
/* stylelint-disable order/properties-order, at-rule-empty-line-before */
.password-page {
  display: grid;
  grid-template-rows: auto 1fr;
  min-height: 100vh;
  padding: var(--mrr-space-5);
  color: var(--mrr-foreground);
  background-color: var(--mrr-app-shell-bg);
}
.page-toolbar { display: flex; align-items: center; justify-content: space-between; width: min(620px, 100%); margin: 0 auto; }
.environment-badge { display: inline-flex; gap: 8px; align-items: center; padding: 7px 11px; font-size: 12px; font-weight: 650; color: var(--mrr-muted-foreground); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-pill); }
.status-dot { width: 7px; height: 7px; background: var(--color-warning); border-radius: 50%; box-shadow: none; }
.password-card { align-self: center; width: min(620px, 100%); padding: clamp(28px, 5vw, 48px); margin: var(--mrr-space-6) auto; background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-2xl); box-shadow: var(--mrr-shadow-md); }
.security-mark { display: grid; width: 52px; height: 52px; font-size: 25px; color: var(--color-warning); border-radius: var(--mrr-radius-xl); place-items: center; }

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .security-mark {
    background: color-mix(in srgb, var(--color-warning) 12%, var(--mrr-card));
    border: 1px solid color-mix(in srgb, var(--color-warning) 22%, var(--mrr-border));
  }
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .environment-badge { background: color-mix(in srgb, var(--mrr-card) 90%, transparent); }
  .status-dot { box-shadow: 0 0 0 3px color-mix(in srgb, var(--color-warning) 15%, transparent); }
}

/* Chrome 86 回退：安全标识块的警示底色不能失效成透明线框。 */
@supports not (color: color-mix(in srgb, #000 50%, #fff)) {
  .security-mark {
    background: var(--mrr-tone-warning-soft);
    border: 1px solid var(--mrr-tone-warning-border);
  }
}
.card-heading { margin: var(--mrr-space-5) 0; }
.card-heading > span { font-size: var(--mrr-font-size-xs); font-weight: 750; color: var(--mrr-tone-warning-ink); text-transform: uppercase; letter-spacing: 0.1em; }
.card-heading h1 { margin: var(--mrr-space-2) 0 0; font-size: clamp(25px, 4vw, 32px); letter-spacing: -0.03em; }
.card-heading p { margin: var(--mrr-space-3) 0 0; font-size: 13px; line-height: 1.7; color: var(--mrr-muted-foreground); }
.password-form { margin-top: var(--mrr-space-5); }
.visibility-button { display: grid; width: 28px; height: 28px; padding: var(--mrr-space-1); color: var(--mrr-muted-foreground); cursor: pointer; background: transparent; border: 0; place-items: center; }
.visibility-button:focus { outline: 2px solid var(--mrr-ring); outline-offset: -2px; border-radius: var(--mrr-radius-sm); }
.strength-row { display: grid; grid-template-columns: 1fr auto; gap: var(--mrr-space-3); align-items: center; width: 100%; margin-top: var(--mrr-space-2); font-size: var(--mrr-font-size-xs); color: var(--mrr-muted-foreground); }
.password-rules { display: grid; gap: 4px; padding: var(--mrr-space-4); font-size: 12px; line-height: 1.6; color: var(--mrr-muted-foreground); background: var(--mrr-muted); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-md); }
.password-rules strong { color: var(--mrr-foreground); }
.card-actions { display: flex; gap: var(--mrr-space-3); justify-content: flex-end; margin-top: var(--mrr-space-5); }
@media (max-width: 620px) {
  .password-page { padding: var(--mrr-space-3); }
  .password-card { padding: var(--mrr-space-5); }
  .card-actions { flex-direction: column-reverse; }
  .card-actions :deep(.el-button) { width: 100%; margin-left: 0; }
}
@media (max-width: 360px) {
  .password-page { padding-inline: var(--mrr-space-2); }
  .password-card { padding-inline: var(--mrr-space-3); }
  .card-heading h1 { font-size: var(--mrr-font-size-title-compact); }
}
</style>
