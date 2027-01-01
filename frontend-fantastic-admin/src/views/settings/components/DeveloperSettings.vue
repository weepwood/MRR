<script setup lang="ts">
import type { EffectiveSystemSettings } from '@/utils/system-settings'

const settings = defineModel<EffectiveSystemSettings>({ required: true })
</script>

<template>
  <section class="setting-section">
    <el-alert
      type="warning"
      :closable="false"
      show-icon
      title="开发者模式只在启动参数允许、请求经过可信本机 Nginx 且客户端命中白名单时生效；无效或过期 Token 始终会被拒绝。"
    />

    <div class="setting-row">
      <div>
        <strong data-settings-search-target="legacy-archive" tabindex="-1">兼容旧版影像档案袋调用</strong>
        <p>允许白名单中的旧系统无 Token 读取影像档案袋；不会开放其他后台接口。</p>
      </div>
      <el-switch v-model="settings.developerModeEnabled" aria-label="兼容旧版影像档案袋调用" inline-prompt active-text="启用" inactive-text="关闭" />
    </div>

    <div class="setting-row danger-row">
      <div>
        <strong data-settings-search-target="developer-api" tabindex="-1">登录后跳过 API 业务权限</strong>
        <p>白名单来源中的已登录用户可调用受保护 API；仍需有效账号和 Token，审计记录继续使用真实用户身份。</p>
      </div>
      <el-switch
        v-model="settings.developerModeApiAccessEnabled"
        aria-label="登录后跳过 API 业务权限"
        :disabled="!settings.developerModeEnabled"
        inline-prompt
        active-text="启用"
        inactive-text="关闭"
      />
    </div>

    <el-alert
      v-if="settings.developerModeApiAccessEnabled"
      type="error"
      :closable="false"
      show-icon
      title="此开关会跳过角色业务权限，包括病案修改、OSS 迁移、用户角色和系统设置等操作，仅应在受控开发或联调环境短时开启。"
    />

    <div class="trusted-sources-card">
      <div class="trusted-sources-heading">
        <div>
          <strong data-settings-search-target="trusted-sources" tabindex="-1">允许访问的客户端 IP / 网段</strong>
          <p>请求必须先经过本机 Nginx。后端只在确认代理来源可信后，才读取 X-Forwarded-For 或 X-Real-IP。</p>
        </div>
        <el-tag type="info" effect="plain">
          每行一个
        </el-tag>
      </div>

      <el-input
        v-model="settings.developerModeAllowedSources"
        type="textarea"
        :rows="7"
        resize="vertical"
        spellcheck="false"
        placeholder="192.0.2.20&#10;192.0.2.0/24&#10;198.51.100.128/25&#10;::1"
      />

      <div class="source-examples">
        <span><code>192.0.2.20</code> 单台电脑</span>
        <span><code>192.0.2.0/24</code> 一个 IPv4 网段</span>
        <span><code>198.51.100.128/25</code> 较小 IPv4 网段</span>
        <span><code>::1</code> 本机 IPv6</span>
      </div>

      <el-alert
        v-if="settings.developerModeEnabled && !settings.developerModeAllowedSources.trim()"
        type="error"
        :closable="false"
        show-icon
        title="当前白名单为空，保存前需要至少配置一个 IP 或网段。"
      />
    </div>

    <div class="developer-grid">
      <article>
        <span><FaIcon name="i-lucide:folder-lock" /></span>
        <div><strong>匿名只读范围</strong><p>无 Token 只允许影像档案袋查询和图片读取，不能进入后台管理 API。</p></div>
      </article>
      <article>
        <span><FaIcon name="i-lucide:shield-ellipsis" /></span>
        <div><strong>真实账号审计</strong><p>API 权限旁路仍使用登录账号，用户 ID、操作日志和数据关联不会变成虚拟身份。</p></div>
      </article>
    </div>
  </section>
</template>

<style scoped>
.setting-section { display: grid; gap: var(--mrr-space-5); }

.setting-row { display: flex; gap: var(--mrr-space-4); align-items: center; justify-content: space-between; padding: var(--settings-group-inset); background: var(--mrr-card); border-radius: var(--mrr-radius-card); }

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .setting-row {
    border: 1px solid color-mix(in srgb, var(--color-warning) 25%, var(--mrr-border));
  }
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .danger-row {
    border-color: color-mix(in srgb, var(--el-color-danger) 35%, var(--mrr-border));
  }
}

.setting-row strong,
.trusted-sources-card strong { font-size: var(--mrr-font-size-sm); font-weight: 600; }

.setting-row p,
.trusted-sources-card p { margin: 3px 0 0; font-size: var(--mrr-font-size-xs); line-height: 1.6; color: var(--mrr-muted-foreground); }

.trusted-sources-card { display: grid; gap: var(--mrr-space-4); padding: var(--settings-group-inset); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-card); }

/* Chrome 86 回退：警示区与危险区的边界色是「这里的设置有风险」的唯一提示。 */
@supports not (color: color-mix(in srgb, #000 50%, #fff)) {
  .setting-row {
    border: 1px solid var(--mrr-tone-warning-border);
  }

  .danger-row {
    border-color: var(--mrr-tone-danger-border);
  }
}

.trusted-sources-heading { display: flex; gap: var(--mrr-space-4); align-items: center; justify-content: space-between; }

.trusted-sources-card :deep(.el-textarea__inner) { font-family: var(--mrr-font-mono); line-height: 1.6; }

.source-examples { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px 16px; font-size: var(--mrr-font-size-xs); line-height: 1.6; color: var(--mrr-muted-foreground); }

.source-examples span { min-width: 0; overflow-wrap: anywhere; }

.source-examples code { padding: 2px 5px; margin-right: 4px; font-size: var(--mrr-font-size-xs); color: var(--mrr-tone-primary-ink); background: var(--mrr-muted); border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px)); }

.developer-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-4); }

.developer-grid article { display: flex; gap: var(--mrr-space-3); padding: var(--mrr-space-4); background: var(--mrr-muted); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-lg); }

.developer-grid article > span { color: var(--color-warning); }

.developer-grid p { margin: 4px 0 0; font-size: var(--mrr-font-size-xs); line-height: 1.6; color: var(--mrr-muted-foreground); }

@media (max-width: 680px) {
  .developer-grid,
  .source-examples { grid-template-columns: 1fr; }

  .trusted-sources-heading { flex-direction: column; align-items: stretch; }
}
</style>
