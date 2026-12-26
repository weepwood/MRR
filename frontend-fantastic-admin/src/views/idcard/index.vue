<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import { hasPermission } from '@/utils/session'

const ScanImgPage = defineAsyncComponent(() => import('./ScanWorkspace.vue'))
const userStore = useUserStore()
const route = useRoute()
const router = useRouter()
const searchInput = ref<{ focus: () => void }>()
const resultTitle = ref<HTMLHeadingElement>()
const idCard = ref('')
const activeId = ref('')

const validId = (value: string) => /^\d{15}(?:\d{2}[\dX])?$/i.test(value)
const canSearch = computed(() => hasPermission('search:read') && hasPermission('record:read'))
const notice = ref('')
let generation = 0
const cleanRoute = computed(() => route.name === 'idcardSearch' && !route.hash && !Object.keys(route.query).length)
const isValid = computed(() => canSearch.value && cleanRoute.value && validId(idCard.value.trim()))

const invalid = computed(() => Boolean(idCard.value) && !isValid.value)

// 先替换历史条目，再把旧深链中的号码交给当前会话。首次请求仍须由代理脱敏。
watch(() => route.fullPath, async () => {
  if (route.name !== 'scanImg' && route.name !== 'idcardSearch') { return }
  if (cleanRoute.value) { return }
  const value = route.params.idCard
  const legacy = route.name === 'scanImg'
  const allowed = canSearch.value
  resetSearch()
  const current = generation
  try {
    const failure = await router.replace({ name: 'idcardSearch', query: {}, hash: '' })
    if (current !== generation) { return }
    if (failure || !cleanRoute.value) {
      notice.value = '无法清理旧查询链接，请重新打开查询页'
      return
    }
    if (!legacy || !allowed || !canSearch.value) { return }
    if (typeof value !== 'string' || !validId(value)) {
      notice.value = '旧查询链接无效，请重新输入身份证号'
      return
    }
    activeId.value = value
  }
  catch {
    if (current === generation) { notice.value = '无法清理旧查询链接，请重新打开查询页' }
  }
}, { immediate: true, flush: 'sync' })

watch(activeId, (id, _, onCleanup) => {
  if (!id) { return }
  const focusTitle = () => resultTitle.value?.focus()
  // 旧链接直达时，启动遮罩尚未移除，浏览器会忽略隐藏内容的 focus。
  if (document.documentElement.dataset.mrrStartup === 'pending') {
    window.addEventListener('mrr:app-ready', focusTitle, { once: true })
    onCleanup(() => window.removeEventListener('mrr:app-ready', focusTitle))
  }
  else {
    focusTitle()
  }
}, { flush: 'post' })

function handleSearch() {
  if (!isValid.value) {
    return
  }
  // 仅在当前页面内存传递，不进入路由、浏览器历史或持久化存储。
  generation++
  notice.value = ''
  activeId.value = idCard.value.trim()
  idCard.value = ''
}
function resetSearch() {
  generation++
  notice.value = ''
  activeId.value = ''
  idCard.value = ''
}

function denied() {
  resetSearch()
  notice.value = '访问权限已失效，请重新确认登录和权限'
}

async function returnToSearch() {
  resetSearch()
  await nextTick()
  searchInput.value?.focus()
}

// 账号切换/退出时同步销毁当前查询；刷新或离开路由也不会恢复身份证。
onMounted(() => window.addEventListener('pagehide', resetSearch))
onBeforeUnmount(() => {
  window.removeEventListener('pagehide', resetSearch)
  resetSearch()
})
watch([() => userStore.token, () => userStore.sessionEpoch], resetSearch, { flush: 'sync' })
watch(canSearch, (allowed) => {
  if (!allowed) { resetSearch() }
}, { flush: 'sync' })
</script>

<template>
  <main v-if="activeId" class="query-results">
    <div class="query-results-toolbar">
      <h1 ref="resultTitle" class="mrr-focus-surface" tabindex="-1">
        病案图像查询结果
      </h1>
      <el-button @click="returnToSearch">
        返回查询
      </el-button>
    </div>
    <ScanImgPage :key="activeId" :id-card="activeId" @denied="denied" />
  </main>
  <main v-else class="search-page">
    <section class="search-card" aria-labelledby="search-title">
      <header class="search-header">
        <i class="i-lucide:file-search search-logo" aria-hidden="true" />
        <h1 id="search-title">
          病案图像查询
        </h1>
      </header>
      <p class="search-subtitle">
        输入身份证号，查看对应的住院病案图像。
      </p>
      <label for="patient-id">患者身份证号</label>
      <el-input
        id="patient-id"
        ref="searchInput"
        v-model="idCard"
        :disabled="!canSearch || !cleanRoute"
        size="large"
        placeholder="请输入15位或18位身份证号"
        maxlength="18"
        clearable
        autocomplete="off"
        :aria-invalid="invalid"
        aria-describedby="search-hint"
        @keyup.enter="handleSearch"
      />
      <p id="search-hint" class="search-hint" :class="{ invalid }" aria-live="polite">
        {{ !canSearch ? '查询需要病案搜索和影像读取权限' : invalid ? '请检查格式，应为 15 位数字或 18 位号码，末位可为 X。' : '支持 15 位或 18 位身份证号。' }}
      </p>
      <p v-if="notice" role="alert" class="search-hint invalid">
        {{ notice }}
      </p>
      <MrrFilterActionButton
        action="search"
        type="primary"
        size="large"
        :disabled="!isValid"
        class="search-btn"
        @click="handleSearch"
      >
        查询病案
      </MrrFilterActionButton>
    </section>
  </main>
</template>

<style scoped>
.query-results {
  display: flex;
  flex-direction: column;
  height: 100vh;
  min-height: 0;
  background: var(--mrr-app-shell-bg);
}

.query-results-toolbar {
  display: flex;
  flex: none;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  padding: var(--mrr-space-2) var(--mrr-space-4);
  background: var(--mrr-card);
  border-bottom: 1px solid var(--mrr-border);
}

.query-results-toolbar h1 {
  margin: 0;
  font-size: var(--mrr-font-size-lg);
  font-weight: 700;
  color: var(--mrr-foreground);
}

.query-results :deep(.image-gallery) {
  flex: 1;
  height: auto;
  min-height: 0;
}

.search-page {
  display: grid;
  place-items: center;
  min-height: 100vh;
  padding: var(--mrr-space-4);
  color: var(--mrr-foreground);
  background: var(--mrr-app-shell-bg);
}

.search-card {
  box-sizing: border-box;
  width: min(100%, 460px);
  padding: var(--mrr-space-8);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  box-shadow: var(--mrr-shadow-xs);
}

.search-header {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
}

.search-logo {
  font-size: var(--mrr-font-size-title);
  color: var(--mrr-primary);
}

.search-header h1 {
  margin: 0;
  font-size: var(--mrr-font-size-title-compact);
}

.search-subtitle,
.search-hint {
  margin: var(--mrr-space-2) 0 var(--mrr-space-5);
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

.search-card label {
  display: block;
  margin-bottom: var(--mrr-space-2);
  font-size: var(--mrr-font-size-md);
  font-weight: 600;
}

.search-hint.invalid {
  color: var(--mrr-tone-danger);
}

.search-btn {
  width: 100%;
}

@media (max-width: 520px) {
  .search-card {
    padding: var(--mrr-card-inset);
  }
}
</style>
