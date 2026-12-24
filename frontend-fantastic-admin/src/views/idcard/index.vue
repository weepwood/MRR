<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import { hasPermission } from '@/utils/session'

const ScanImgPage = defineAsyncComponent(() => import('../scan-img/index.vue'))
const userStore = useUserStore()
const route = useRoute()
const router = useRouter()
const searchInput = ref<{ focus: () => void }>()
const idCard = ref('')
const activeId = ref('')

const validId = (value: string) => /^\d{15}(?:\d{2}[\dX])?$/i.test(value)
const canSearch = computed(() => hasPermission('search:read'))
const isValid = computed(() => canSearch.value && validId(idCard.value.trim()))

const invalid = computed(() => Boolean(idCard.value) && !isValid.value)

// 保留已授权的旧深链；普通查询不再生成它。旧URL仍可能出现在历史/代理日志。
watch(() => route.params.idCard, (value) => {
  activeId.value = canSearch.value && typeof value === 'string' && validId(value) ? value : ''
  idCard.value = ''
}, { immediate: true, flush: 'sync' })

function handleSearch() {
  if (!isValid.value) {
    return
  }
  // 仅在当前页面内存传递，不进入路由、浏览器历史或持久化存储。
  activeId.value = idCard.value.trim()
  idCard.value = ''
}
function resetSearch() {
  activeId.value = ''
  idCard.value = ''
  if (route.params.idCard) { void router.replace({ name: 'idcardSearch', query: {}, hash: '' }) }
}

async function returnToSearch() {
  resetSearch()
  await nextTick()
  searchInput.value?.focus()
}

// 账号切换/退出时同步销毁当前查询；刷新或离开路由也不会恢复身份证。
watch(() => userStore.token, resetSearch, { flush: 'sync' })
watch(canSearch, (allowed) => {
  if (!allowed) { resetSearch() }
}, { flush: 'sync' })
</script>

<template>
  <div v-if="activeId" class="query-results">
    <div class="query-results-toolbar">
      <el-button @click="returnToSearch">
        返回查询
      </el-button>
    </div>
    <ScanImgPage :key="activeId" :id-card="activeId" />
  </div>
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
        :disabled="!canSearch"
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
        {{ !canSearch ? '缺少病案搜索权限' : invalid ? '请检查格式，应为 15 位数字或 18 位号码，末位可为 X。' : '支持 15 位或 18 位身份证号。' }}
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
  flex: none;
  padding: var(--mrr-space-2) var(--mrr-space-4);
  background: var(--mrr-card);
  border-bottom: 1px solid var(--mrr-border);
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
