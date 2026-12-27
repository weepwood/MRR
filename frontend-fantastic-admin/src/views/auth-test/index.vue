<script setup lang="ts">
import type { AuthTestHistoryEvent, AuthTestHistoryItem } from './types'
import { computed, ref, watch } from 'vue'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSegmentedTabs from '@/components/MrrSegmentedTabs/index.vue'
import { useUserStore } from '@/store/modules/user'
import { tableSequenceColumn } from '@/utils/table-sequence'
import ExternalArchiveTicketTester from './components/ExternalArchiveTicketTester.vue'
import JwtLoginTester from './components/JwtLoginTester.vue'
import OssDiagnosticsTester from './components/OssDiagnosticsTester.vue'
import ProtectedApiTester from './components/ProtectedApiTester.vue'

defineOptions({ name: 'AuthenticationApiTestPage' })

const userStore = useUserStore()
const activeTab = ref('external')
const history = ref<AuthTestHistoryItem[]>([])
let historySequence = 0

watch(() => userStore.sessionEpoch, () => {
  history.value = []
  activeTab.value = 'external'
}, { flush: 'sync' })

const apiBaseUrl = computed(() => import.meta.env.DEV ? '/proxy/' : import.meta.env.VITE_APP_API_BASEURL)
const permissionCount = computed(() => userStore.permissions.length)

function record(event: AuthTestHistoryEvent) {
  history.value.unshift({
    ...event,
    id: ++historySequence,
    requestedAt: new Date().toLocaleTimeString('zh-CN', { hour12: false }),
  })
  history.value = history.value.slice(0, 30)
}
</script>

<template>
  <MrrPageShell compact class="auth-test-page mrr-page-shell--header-tabs">
    <MrrPageHeader
      title="认证与外部访问测试台"
      description="检查认证配置，查看接口响应。"
    >
      <template #badge>
        <MrrInfoTip label="生产 Secret 安全说明" content="生产 HMAC Secret 不应保存在前端。测试页中的 Secret 只存在于当前页面内存，正式 HIS/EMR 接入必须由外部系统后端签名。" />
      </template>
    </MrrPageHeader>

    <dl class="test-context" aria-label="认证测试环境概览">
      <div>
        <dt>当前账号</dt>
        <dd>{{ userStore.profile.displayName || userStore.profile.username || userStore.account || '未登录' }}</dd>
        <dd class="context-note">
          {{ userStore.profile.roleName || userStore.profile.roleCode || '无角色信息' }}
        </dd>
      </div>
      <div>
        <dt>当前权限</dt>
        <dd>{{ permissionCount }} 项</dd>
        <dd class="context-note">
          需 user:manage，后端实时校验
        </dd>
      </div>
      <div>
        <dt>API Base URL</dt>
        <dd><code>{{ apiBaseUrl }}</code></dd>
        <dd class="context-note">
          仅允许本服务地址
        </dd>
      </div>
      <div>
        <dt>最近记录</dt>
        <dd>{{ history.length }} / 30</dd>
        <dd class="context-note">
          仅本页保留，刷新后清空
        </dd>
      </div>
    </dl>

    <MrrSegmentedTabs :key="userStore.sessionEpoch" v-model="activeTab" label="认证接口测试视图" class="test-tabs" sticky>
      <el-tab-pane name="external">
        <template #label>
          <span class="tab-full">外部影像票据</span><span class="tab-short" aria-hidden="true">票据</span>
        </template>
        <ExternalArchiveTicketTester @record="record" />
      </el-tab-pane>
      <el-tab-pane name="login">
        <template #label>
          <span class="tab-full">内部登录与 JWT</span><span class="tab-short" aria-hidden="true">登录</span>
        </template>
        <JwtLoginTester @record="record" />
      </el-tab-pane>
      <el-tab-pane name="request">
        <template #label>
          <span class="tab-full">受保护接口调试</span><span class="tab-short" aria-hidden="true">接口</span>
        </template>
        <ProtectedApiTester @record="record" />
      </el-tab-pane>
      <el-tab-pane name="oss">
        <template #label>
          <span class="tab-full">OSS 检查</span><span class="tab-short" aria-hidden="true">OSS</span>
        </template>
        <OssDiagnosticsTester v-if="activeTab === 'oss'" @record="record" />
      </el-tab-pane>
      <el-tab-pane name="history">
        <template #label>
          <span class="tab-full">请求记录</span><span class="tab-short" aria-hidden="true">记录</span>
        </template>
        <MrrSectionCard title="本页请求记录" description="最多保留最近 30 条。HTTP 状态表示请求结果，检查结论表示业务校验结果。">
          <template #actions>
            <el-button text :disabled="!history.length" @click="history = []">
              清空
            </el-button>
          </template>
          <el-table :data="history" empty-text="尚未发送测试请求">
            <el-table-column v-bind="tableSequenceColumn()" />
            <el-table-column prop="requestedAt" label="时间" width="100" />
            <el-table-column prop="name" label="场景" width="150" />
            <el-table-column prop="method" label="方法" width="90" />
            <el-table-column prop="path" label="路径" min-width="260" show-overflow-tooltip />
            <el-table-column label="HTTP 状态" width="116" class-name="mrr-table-status-column">
              <template #default="{ row }">
                <MrrStatusTag :tone="row.status >= 200 && row.status < 300 ? 'success' : 'danger'" :label="String(row.status)" />
              </template>
            </el-table-column>
            <el-table-column label="耗时" width="110">
              <template #default="{ row }">
                {{ row.durationMs }} ms
              </template>
            </el-table-column>
            <el-table-column label="检查结论" width="100" class-name="mrr-table-status-column">
              <template #default="{ row }">
                <MrrStatusTag v-if="row.outcome" :tone="row.outcome === 'passed' ? 'success' : row.outcome === 'warning' ? 'warning' : 'danger'" :label="row.outcome === 'passed' ? '通过' : row.outcome === 'warning' ? '需关注' : '未通过'" />
                <span v-else>—</span>
              </template>
            </el-table-column>
          </el-table>
        </MrrSectionCard>
      </el-tab-pane>
    </MrrSegmentedTabs>
  </MrrPageShell>
</template>

<style scoped>
.test-context {
  display: grid;
  grid-template-columns: 1fr 1.35fr 1.5fr 0.85fr;
  gap: var(--mrr-space-3) 0;
  padding: var(--mrr-space-3) 0;
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.test-context > div {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-2);
  align-content: flex-start;
  align-items: baseline;
  min-width: 0;
  padding: 0 var(--mrr-card-inset);
  overflow-wrap: anywhere;
  border-left: 1px solid var(--mrr-border);
}

.test-context > div:first-child {
  border-left: 0;
}

.test-context dd {
  min-width: 0;
  margin: 0;
}

.test-context dd:not(.context-note) {
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--mrr-foreground);
}

.test-context code {
  font-family: var(--mrr-font-mono);
}

.context-note {
  flex-basis: 100%;
}

.test-tabs,
.test-tabs :deep(.el-tab-pane) {
  min-width: 0;
  max-width: 100%;
}

@media (max-width: 1100px) {
  .test-context {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .test-context > div:nth-child(odd) {
    border-left: 0;
  }
}

.tab-short {
  display: none;
}

@media (max-width: 720px) {
  .test-tabs {
    --mrr-segmented-item-padding: 0;
    --mrr-segmented-item-flex: 1 1 0;
  }

  .test-tabs > :deep(.el-tabs__header .el-tabs__nav-wrap),
  .test-tabs > :deep(.el-tabs__header .el-tabs__nav-scroll),
  .test-tabs > :deep(.el-tabs__header .el-tabs__nav) {
    width: 100%;
  }

  .test-context > div {
    padding-inline: var(--mrr-space-3);
  }
}

/* 窄桌面复用短标签，完整名称仍供辅助技术读取。 */
@media (max-width: 720px), (min-width: 960px) and (max-width: 1199px) {
  .tab-short {
    display: inline;
  }

  .tab-full {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
}

@media (min-width: 1200px) {
  .auth-test-page {
    --mrr-header-tabs-width: calc(40 * var(--mrr-font-size-md));
  }
}
</style>
