<script setup lang="ts">
import { onScopeDispose, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  clearExternalArchiveSession,
  exchangeExternalArchiveTicket,
  externalLogoutStatus,
  getExternalArchiveContext,
  logoutExternalArchive,
  setExternalArchiveSession,
} from '@/api/modules/external-archive'
import { beginArchiveEntry, firstQueryValue } from '@/utils/archive-access-mode'
import { chooseArchiveCase } from '@/utils/archive-case-selection'

const DEFAULT_REQUEST_TIMEOUT = 60_000
const EXTENDED_REQUEST_TIMEOUT = 180_000
const RECOVERABLE_ERROR_CODES = new Set(['ECONNABORTED', 'ETIMEDOUT', 'ERR_NETWORK'])
const RECOVERABLE_HTTP_STATUS = new Set([408, 425, 429, 502, 503, 504])

interface ExternalArchiveError {
  code?: string
  isAxiosError?: boolean
  message?: string
  response?: {
    status?: number
  }
}

const route = useRoute()
const router = useRouter()
const loading = ref(true)
const errorMessage = ref('')
const recoverableError = ref(false)

let pending: AbortController | undefined
onScopeDispose(() => pending?.abort())

function isRecoverableError(error: unknown): boolean {
  const candidate = error as ExternalArchiveError
  if (candidate.code && RECOVERABLE_ERROR_CODES.has(candidate.code)) {
    return true
  }

  const status = candidate.response?.status
  if (status && RECOVERABLE_HTTP_STATUS.has(status)) {
    return true
  }

  if (candidate.isAxiosError && !candidate.response) {
    return true
  }

  return /timeout|timed out|network error/i.test(candidate.message || '')
}

async function initialize(timeout = DEFAULT_REQUEST_TIMEOUT) {
  pending = beginArchiveEntry()
  const { signal } = pending
  const ticket = firstQueryValue(route.query.ticket)
  const requestOptions = { timeout, signal }

  loading.value = true
  errorMessage.value = ''
  recoverableError.value = false
  clearExternalArchiveSession()
  try {
    // 旧 Cookie 可能对应另一位患者，票据超时只允许重试原票据。
    const response = ticket
      ? await exchangeExternalArchiveTicket(ticket, requestOptions)
      : await getExternalArchiveContext(requestOptions)
    if (signal.aborted) { return }
    const nextSession = response.data
    if (!nextSession?.cases?.length || !Number.isFinite(nextSession.expiresIn) || nextSession.expiresIn <= 0) {
      throw new Error('外部系统未授权任何可访问的影像病案')
    }
    const selected = chooseArchiveCase(nextSession.cases, firstQueryValue(route.query.bah), firstQueryValue(route.query.sjh), true)
    if (!selected) {
      errorMessage.value = '未能确认指定的住院记录，请从外部系统重新发起访问'
      return
    }
    setExternalArchiveSession(nextSession)

    await router.replace({
      path: '/archive',
      query: {
        external: 'ticket',
        bah: selected.bah,
        ...(selected.sjh ? { sjh: selected.sjh } : {}),
      },
    })
  }
  catch (error: unknown) {
    if (signal.aborted) { return }
    clearExternalArchiveSession()
    if (isRecoverableError(error)) {
      recoverableError.value = true
      errorMessage.value = '网络较慢或服务暂时没有响应。你可以继续等待，或重新发起访问。'
      return
    }

    errorMessage.value = ticket
      ? '影像访问未获授权，请从外部系统重新发起访问'
      : (error as ExternalArchiveError)?.message || '外部影像访问链接无效或已过期'
  }
  finally {
    if (!signal.aborted) { loading.value = false }
  }
}

function continueWaiting() {
  void initialize(EXTENDED_REQUEST_TIMEOUT)
}

function retry() {
  void initialize(DEFAULT_REQUEST_TIMEOUT)
}

function goBack() {
  router.back()
}

watch(() => route.query, () => {
  if (route.name === 'externalArchive' && route.query.exit !== '1') { void initialize() }
}, { immediate: true })
</script>

<template>
  <main class="external-archive-state">
    <h1 class="sr-only">
      {{ route.query.exit === '1' ? '退出外部调阅' : '外部影像调阅' }}
    </h1>
    <div v-if="route.query.exit === '1'" role="status">
      <el-result v-if="externalLogoutStatus === 'pending'" icon="info" title="正在退出外部调阅" />
      <el-result v-else-if="externalLogoutStatus === 'done'" icon="success" title="已退出外部调阅" sub-title="请关闭此页面。" />
      <el-result v-else-if="externalLogoutStatus === 'failed'" icon="warning" title="尚未确认退出" sub-title="请在此页重试。若已在其他窗口重新调阅，请从新窗口退出。">
        <template #extra>
          <el-button type="primary" @click="logoutExternalArchive">
            重试退出
          </el-button>
        </template>
      </el-result>
      <el-result v-else icon="warning" title="无法确认退出状态" sub-title="请联系管理员确认会话状态。" />
    </div>
    <div v-else-if="loading">
      <el-result icon="info" title="正在验证外部影像访问票据" sub-title="验证完成后将自动打开影像档案袋" />
    </div>
    <div v-else-if="recoverableError">
      <el-result icon="warning" title="连接时间较长" :sub-title="errorMessage">
        <template #extra>
          <div class="recovery-actions">
            <el-button type="primary" @click="continueWaiting">
              继续等待
            </el-button>
            <el-button @click="retry">
              重新尝试
            </el-button>
            <el-button @click="goBack">
              返回上一页
            </el-button>
          </div>
        </template>
      </el-result>
    </div>
    <div v-else-if="errorMessage">
      <el-result icon="error" title="无法访问影像档案袋" :sub-title="errorMessage" />
    </div>
  </main>
</template>

<style scoped>
.external-archive-state {
  display: grid;
  place-items: center;
  min-height: 100vh;
  background: var(--surface-muted);
}

.recovery-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: center;
}
</style>
