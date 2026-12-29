<script setup lang="ts">
import type { InputInstance } from 'element-plus'
import { computed, ref, useId, watch } from 'vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrInputLengthBadge from '@/components/MrrInputLengthBadge/index.vue'
import {
  archiveAccessMode,
  shouldShowArchiveSearchCard,
} from '@/utils/archive-access-mode'
import {
  describeIdCardInput,
  describeMedicalRecordCodeInput,
  normalizeIdCardInput,
} from '@/utils/identifier-input'
import { MEDICAL_RECORD_CODE_LENGTH, requiresSjhForBah } from '@/utils/medical-record-code'
import { hasPermission } from '@/utils/session'
import { ARCHIVE_SEARCH_RULES } from './archive-search-rules'

defineOptions({ name: 'ArchiveSearchBar' })

const props = withDefaults(defineProps<{
  loading?: boolean
  /**
   * 空态（尚未查询）使用：显示可见字段标签，并保留无障碍查询规则说明。
   * 查询后的 320px 侧栏保持紧凑结构（标签容器 display: contents），号码宽度约束不变。
   */
  labelled?: boolean
  embedded?: boolean
  disabled?: boolean
  errorId?: string
}>(), {
  loading: false,
  labelled: false,
  embedded: false,
  disabled: false,
})

const emit = defineEmits<{
  search: []
}>()
const searchBah = defineModel<string>('searchBah', { default: '' })
const searchSjh = defineModel<string>('searchSjh', { default: '' })
const searchIdCard = defineModel<string>('searchIdCard', { default: '' })

const canSearchIdCard = computed(() => hasPermission('record:read') && hasPermission('search:read'))
const recordInput = ref<InputInstance>()
function focusRecordNumber() {
  if (!recordInput.value || props.disabled) { return }
  recordInput.value.focus()
  recordInput.value.select()
}
const shelfInput = ref<InputInstance>()
const idCardInput = ref<InputInstance>()
function focusField(field: 'bah' | 'sjh' | 'idCard') {
  const target = { bah: recordInput, sjh: shelfInput, idCard: canSearchIdCard.value ? idCardInput : recordInput }[field]
  if (!props.disabled) { target.value?.focus() }
}
defineExpose({ focusRecordNumber, focusField })

const showSearchCard = computed(() => shouldShowArchiveSearchCard(archiveAccessMode.value))
const hintId = `archive-search-hint-${useId()}`
const fieldTag = computed(() => props.labelled ? 'label' : 'div')
const describedBy = computed(() => [props.labelled ? hintId : undefined, props.errorId].filter(Boolean).join(' ') || undefined)

const bahHint = computed(() => describeMedicalRecordCodeInput(searchBah.value))
const sjhHint = computed(() => describeMedicalRecordCodeInput(searchSjh.value))
const idCardHint = computed(() => describeIdCardInput(searchIdCard.value))

/**
 * 位数徽标只在输入框聚焦时显示：离开输入框后号码仍按原始值展示，
 * 常驻徽标反而和号码抢 141px 半栏的空间。
 */
const focusedField = ref<'bah' | 'sjh' | 'idCard' | null>(null)

/** 身份证号优先于病案号/上架号生效，此时上架号不再强制。 */
const idCardTakesOver = computed(() => canSearchIdCard.value && Boolean(normalizeIdCardInput(searchIdCard.value)))
const sjhRequired = computed(() => !idCardTakesOver.value && requiresSjhForBah(searchBah.value))

/**
 * 带可见标签时占位文字不再重复字段名（DESIGN.md §4.3：标签说明字段名，placeholder 补充输入提示）；
 * 紧凑侧栏没有标签，仍保留字段名与必填星号。
 */
const bahPlaceholder = computed(() => props.labelled ? '输入病案号' : '病案号')
const sjhPlaceholder = computed(() => {
  if (props.labelled) { return '输入上架号' }
  return sjhRequired.value ? '上架号 *' : '上架号'
})
const idCardPlaceholder = computed(() => {
  if (!canSearchIdCard.value) { return props.labelled ? '无权限查询' : '身份证号（无权限）' }
  return props.labelled ? '输入身份证号' : '身份证号'
})

watch(searchIdCard, (value) => {
  const normalized = normalizeIdCardInput(value)
  if (normalized !== value) {
    searchIdCard.value = normalized
  }
})

function submitSearch(event?: KeyboardEvent | MouseEvent) {
  if (event && 'isComposing' in event && event.isComposing) { return }
  if (!props.disabled && !props.loading) { emit('search') }
}

function onFieldFocus(field: 'bah' | 'sjh' | 'idCard') {
  focusedField.value = field
}

function onFieldBlur() {
  focusedField.value = null
}
</script>

<template>
  <section v-if="showSearchCard" class="search-card" :class="{ 'is-labelled': props.labelled, 'is-embedded': props.embedded }">
    <div class="search-bar">
      <div class="search-fields">
        <div class="record-search-fields">
          <component :is="fieldTag" class="search-field">
            <span v-if="props.labelled" class="search-field__label">病案号</span>
            <el-input
              ref="recordInput"
              v-model="searchBah"
              name="archive-bah"
              class="archive-identifier-input"
              autocomplete="off"
              aria-label="病案号"
              :aria-describedby="describedBy"
              :disabled="props.disabled"
              clearable
              :placeholder="bahPlaceholder"
              @focus="onFieldFocus('bah')"
              @blur="onFieldBlur()"
              @keyup.enter="submitSearch"
            >
              <template #suffix>
                <MrrInputLengthBadge v-if="focusedField === 'bah'" :length="bahHint.length" :total="MEDICAL_RECORD_CODE_LENGTH" :tone="bahHint.tone" label="病案号" />
              </template>
            </el-input>
          </component>
          <component :is="fieldTag" class="search-field">
            <span v-if="props.labelled" class="search-field__label">
              上架号<em v-if="sjhRequired">（必填）</em>
            </span>
            <el-input
              ref="shelfInput"
              v-model="searchSjh"
              name="archive-sjh"
              class="archive-identifier-input"
              autocomplete="off"
              aria-label="上架号"
              :aria-required="sjhRequired"
              :aria-describedby="describedBy"
              :disabled="props.disabled"
              clearable
              :placeholder="sjhPlaceholder"
              @focus="onFieldFocus('sjh')"
              @blur="onFieldBlur()"
              @keyup.enter="submitSearch"
            >
              <template #suffix>
                <MrrInputLengthBadge v-if="focusedField === 'sjh'" :length="sjhHint.length" :total="MEDICAL_RECORD_CODE_LENGTH" :tone="sjhHint.tone" label="上架号" />
              </template>
            </el-input>
          </component>
        </div>
        <div class="id-card-search-fields">
          <component :is="fieldTag" class="search-field">
            <span v-if="props.labelled" class="search-field__label">身份证号</span>
            <el-input
              ref="idCardInput"
              v-model="searchIdCard"
              name="archive-id-card"
              class="archive-identifier-input"
              autocomplete="off"
              aria-label="身份证号"
              :title="canSearchIdCard ? undefined : '无身份证查询权限'"
              :aria-describedby="canSearchIdCard ? describedBy : undefined"
              :disabled="props.disabled || !canSearchIdCard"
              clearable
              maxlength="18"
              :placeholder="idCardPlaceholder"
              @keyup.enter="submitSearch"
              @focus="onFieldFocus('idCard')"
              @blur="onFieldBlur()"
            >
              <template #suffix>
                <MrrInputLengthBadge v-if="focusedField === 'idCard'" :length="idCardHint.length" :tone="idCardHint.tone" label="身份证号" />
              </template>
            </el-input>
          </component>
          <MrrFilterActionButton action="search" :pending="loading" :busy="loading" :disabled="props.disabled" type="primary" @click="submitSearch">
            查询
          </MrrFilterActionButton>
        </div>
      </div>
      <p v-if="props.labelled" :id="hintId" class="search-hint sr-only">
        {{ ARCHIVE_SEARCH_RULES }}
      </p>
    </div>
  </section>
</template>

<style scoped>
.search-card {
  display: grid;
  gap: var(--mrr-space-3);
  padding: var(--mrr-card-inset-compact);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.search-card.is-embedded {
  padding: 0;
  background: transparent;
  border: 0;
}

.search-bar {
  display: grid;
  gap: 8px;
}

.search-fields {
  display: grid;
  gap: 8px;
}

.record-search-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.record-search-fields .el-input {
  min-width: 0;
}

/* 紧凑模式：标签容器不参与布局，输入框仍是网格的直接子项，与改造前完全一致。 */
.search-field {
  display: contents;
}

.is-labelled .search-field {
  display: grid;
  gap: var(--mrr-space-2);
  min-width: 0;
}

.search-field__label {
  font-size: var(--mrr-font-size-xs);
  font-weight: 600;
  color: var(--mrr-foreground);
}

.search-field__label em {
  font-style: normal;
  color: var(--mrr-tone-warning);
}

/* 带标签时查询按钮与输入框底边对齐。 */
.is-labelled .id-card-search-fields {
  align-items: end;
}

.is-labelled .search-fields {
  gap: var(--mrr-space-3);
}

.id-card-search-fields {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
}

/* 嵌入式表单沿用宿主的按钮宽度。 */
.id-card-search-fields :deep(.el-button) {
  padding-right: 6px;
  padding-left: 6px;
}

/* 阅读侧栏为 18 位号码、位数提示和清除键至少预留 212px。空间不足时两者各占一行。 */
.search-card:not(.is-labelled) .id-card-search-fields {
  --query-width: 72px;

  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
}

.search-card:not(.is-labelled) .id-card-search-fields .el-input {
  flex: 1 1 max(212px, 100% - var(--query-width) - var(--mrr-space-2));
  min-width: 0;
}

.search-card:not(.is-labelled) .id-card-search-fields :deep(.el-button) {
  flex: 1 0 var(--query-width);
}

.search-card:not(.is-labelled) .id-card-search-fields :deep(.el-input__inner) {
  letter-spacing: 0.02em;
}

.is-labelled:not(.is-embedded) .id-card-search-fields :deep(.el-button) {
  min-width: 96px;
  padding-right: var(--mrr-space-3);
  padding-left: var(--mrr-space-3);
}

/* 身份证 18 位是病案号的两倍多字符，收一号字才装得下完整号码。 */
.id-card-search-fields :deep(.el-input__inner) {
  font-size: var(--mrr-font-size-sm);
}
</style>
