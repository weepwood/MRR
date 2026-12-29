<script setup lang="ts">
import type { InputInstance } from 'element-plus'
import type { PickList } from './batch-lookup'
import { computed, nextTick, onDeactivated, ref, shallowRef, watch } from 'vue'
import { lookupArchiveBoxes } from '@/api/modules/archive-boxes'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { useLatestQuery } from '@/composables/useLatestQuery'
import { useUserStore } from '@/store/modules/user'
import { createCsvBlob, downloadBlob } from '@/utils/file-download'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { buildPickList, lookupHeaders, parseBoxLookup } from './batch-lookup'

const open = defineModel<boolean>({ required: true })
const input = ref<InputInstance>()
const table = ref<HTMLTableElement>()
// 取档清单只显示一种箱号，导出仍沿用原 CSV 表头。
const tableHeaders = lookupHeaders.map(label => label === '实际箱号' ? '箱号' : label)
const text = ref('')
const rows = shallowRef<PickList>([])
const duplicates = ref(0)
const message = ref('')
const userStore = useUserStore()
const pageSessionEpoch = userStore.sessionEpoch
const { loading, run, cancel } = useLatestQuery(() => open.value && userStore.isSessionVerified
  && userStore.sessionEpoch === pageSessionEpoch && userStore.sharedSessionIsCurrent())
const boxes = computed(() => new Set(rows.value.map(row => row.box).filter(Boolean)).size)
const missing = computed(() => rows.value.filter(row => row.code === 'NOT_FOUND').length)
const review = computed(() => rows.value.filter(row => row.code !== 'NORMAL' && row.code !== 'NOT_FOUND').length)

function edit() {
  rows.value = []
  message.value = ''
  nextTick(() => input.value?.focus())
}

function clear() {
  cancel()
  text.value = ''
  rows.value = []
  message.value = ''
  duplicates.value = 0
}

watch(open, (visible) => { if (!visible) { clear() } }, { flush: 'sync' })
onDeactivated(() => {
  clear()
  open.value = false
})

function printList() {
  if (!table.value) { throw new Error('请重新查询后打印') }
  // 仅复制本次清单，排除主表、其他窗口和输入草稿。数据始终按文本渲染。
  const sheet = document.createElement('section')
  sheet.className = 'archive-pick-print'
  const heading = document.createElement('h1')
  heading.textContent = `取档清单 · ${rows.value.length} 份 · ${boxes.value} 箱`
  sheet.append(heading, table.value.cloneNode(true))
  document.body.append(sheet)
  document.body.classList.add('archive-pick-printing')
  try { window.print() }
  finally {
    sheet.remove()
    document.body.classList.remove('archive-pick-printing')
  }
}

async function submit(action: 'lookup' | 'csv' | 'print') {
  if (loading.value || !open.value) { return }
  message.value = ''
  let parsed: ReturnType<typeof parseBoxLookup>
  try { parsed = parseBoxLookup(text.value) }
  catch (error) {
    message.value = error instanceof Error ? error.message : '请检查粘贴的编号'
    input.value?.focus()
    return
  }
  const { items } = parsed
  duplicates.value = parsed.duplicates
  await run(async ({ signal }) => {
    const { data } = await lookupArchiveBoxes(items, action !== 'lookup', signal)
    return buildPickList(items, data)
  }, (next) => {
    if (action === 'lookup') {
      rows.value = next
      return
    }
    if (JSON.stringify(next) !== JSON.stringify(rows.value)) {
      rows.value = next
      message.value = '装箱记录已变化，请核对新清单后再操作'
      return
    }
    if (action === 'print') { printList() }
    else {
      const values = next.map(row => [row.box, row.bah, row.sjh, row.status])
      downloadBlob(createCsvBlob(lookupHeaders, values), '取档清单.csv', 1000)
    }
  }, {
    onError(error) {
      if (isSessionAccessDenied(error)) {
        clear()
        message.value = '请重新确认登录状态与查档权限'
        return
      }
      message.value = action === 'lookup' ? '查询未完成，请重试' : '清单核对或输出未完成，请重试'
    },
  })
}
</script>

<template>
  <MrrDialog
    v-model="open" title="批量查档" width="min(680px, calc(100% - 24px))"
    :close-on-click-overlay="false" @opened="input?.focus()"
  >
    <div class="batch-body">
      <template v-if="!rows.length">
        <label for="batch-codes">粘贴一列上架号，或两列病案号、上架号</label>
        <el-input
          id="batch-codes" ref="input" v-model="text" type="textarea" :rows="6" resize="none"
          :disabled="loading" aria-label="查档编号" autocomplete="off" :spellcheck="false"
          placeholder="可直接从 Excel 粘贴，例如&#10;90000001&#10;90000002"
          @input="message = ''" @keydown.ctrl.enter.prevent="submit('lookup')" @keydown.meta.enter.prevent="submit('lookup')"
        />
        <span class="batch-hint">最多 200 份 · 精确匹配，保留前导零</span>
      </template>
      <template v-else>
        <div class="batch-summary" role="status">
          <strong>{{ rows.length }} 份 · {{ boxes }} 箱</strong>
          <span v-if="review" class="needs-review">待核对 {{ review }}</span>
          <span v-if="missing">未找到 {{ missing }}</span>
          <span v-if="duplicates" class="batch-hint">已合并 {{ duplicates }} 行重复编号</span>
        </div>
        <div class="batch-scroll" tabindex="0" role="region" aria-label="按箱号排列的取档清单">
          <table ref="table" class="pick-list" aria-label="取档清单">
            <thead>
              <tr>
                <th v-for="label in tableHeaders" :key="label" scope="col">
                  {{ label }}
                </th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, index) in rows" :key="row.sjh" :class="{ 'new-box': index > 0 && row.box !== rows[index - 1].box }">
                <td>{{ row.box || '—' }}</td>
                <td>{{ row.bah || '—' }}</td>
                <td>{{ row.sjh }}</td>
                <td :class="{ 'needs-review': row.code !== 'NORMAL' }">
                  {{ row.status }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
      <span v-if="message" role="alert" class="needs-review">{{ message }}</span>
    </div>
    <template #footer>
      <template v-if="!rows.length">
        <el-button @click="open = false">
          取消
        </el-button>
        <el-button type="primary" :loading="loading" :disabled="!text.trim()" :auto-insert-space="false" @click="submit('lookup')">
          查询
        </el-button>
      </template>
      <div v-else class="batch-actions">
        <el-button :disabled="loading" @click="edit">
          修改编号
        </el-button>
        <el-button :disabled="loading" @click="submit('csv')">
          导出 CSV
        </el-button>
        <el-button type="primary" :disabled="loading" @click="submit('print')">
          打印清单
        </el-button>
      </div>
    </template>
  </MrrDialog>
</template>

<style scoped>
.batch-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-3);
}

.batch-hint {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.batch-summary,
.batch-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.batch-actions {
  justify-content: flex-end;
  width: 100%;
}

.batch-actions :deep(.el-button) {
  margin: 0;
}

.batch-actions :deep(.el-button:first-child) {
  margin-right: auto;
}

.needs-review {
  color: var(--mrr-tone-warning);
}

.batch-scroll {
  max-height: min(48vh, 460px);
  overflow: auto;
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.pick-list {
  width: 100%;
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  line-height: 1.5;
  text-align: left;
  table-layout: fixed;
  border-spacing: 0;
}

.pick-list th,
.pick-list td {
  padding: var(--mrr-space-2);
  overflow-wrap: anywhere;
}

.pick-list th {
  position: sticky;
  top: 0;
  background: var(--mrr-muted, var(--mrr-card));
}

.pick-list td {
  border-top: 1px solid var(--mrr-border);
}

.pick-list td:first-child {
  font-weight: 600;
}

.pick-list .new-box td {
  border-top-width: 2px;
}

@media (max-width: 480px) {
  .batch-actions :deep(.el-button),
  .pick-list th,
  .pick-list td {
    padding-inline: var(--mrr-space-1);
  }

  .pick-list {
    font-size: var(--mrr-font-size-xs);
  }
}
</style>

<style>
.archive-pick-print {
  display: none;
}

@media print {
  body.archive-pick-printing {
    height: auto !important;
    overflow: visible !important;
  }

  body.archive-pick-printing > :not(.archive-pick-print) {
    display: none !important;
  }

  .archive-pick-print {
    display: block;
    color: #000;
    background: #fff;
  }

  .archive-pick-print h1 {
    padding-bottom: 12pt;
    font-size: 15pt;
  }

  .archive-pick-print .pick-list tr {
    break-inside: avoid;
  }

  .archive-pick-print .pick-list th,
  .archive-pick-print .pick-list td {
    position: static;
    font-size: 10pt;
    color: #000;
    background: #fff;
    border-color: #888;
  }
}
</style>
