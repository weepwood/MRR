import { ElEmpty, ElPagination, ElProgress, ElTable, ElTableColumn, ElTag } from 'element-plus'
import { createApp, h, ref } from 'vue'
import AppEmpty from '../../src/components/AppEmpty/index.vue'
import AppError from '../../src/components/AppError/index.vue'
import AppLoading from '../../src/components/AppLoading/index.vue'
import MrrDataTablePanel from '../../src/components/MrrDataTablePanel/index.vue'
import MrrPageHeader from '../../src/components/MrrPageHeader/index.vue'
import MrrPageShell from '../../src/components/MrrPageShell/index.vue'
import MrrStatusTag from '../../src/components/MrrStatusTag/index.vue'
import { applyThemePalette } from '../../src/utils/theme-palette'
import '@unocss/reset/tailwind-compat.css'
import 'virtual:uno.css'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import '../../src/assets/styles/globals.css'
import '../../src/assets/styles/motion.css'

const params = new URLSearchParams(location.search)
const scheme = params.get('scheme') === 'dark' ? 'dark' : 'light'
document.documentElement.classList.toggle('dark', scheme === 'dark')
document.documentElement.dataset.motion = 'off'
applyThemePalette(document.documentElement, params.get('palette'), scheme)
const rows = [{ name: '合成记录一', description: '合成内容一', state: '完成' }, { name: '合成记录二', description: '合成内容二', state: '失败' }]

createApp({
  setup() {
    const page = ref(2)
    const table = ref<InstanceType<typeof ElTable>>()
    return () => h('main', { style: 'max-width:680px;margin:20px auto;padding:12px;display:grid;gap:12px;background:var(--mrr-card)' }, [
      h(ElTable, { ref: table, data: rows, border: true, stripe: true, highlightCurrentRow: true, style: 'width:100%' }, () => [
        h(ElTableColumn, { prop: 'name', label: '名称', width: 140, fixed: true }),
        h(ElTableColumn, { prop: 'description', label: '说明', width: 400 }),
        h(ElTableColumn, { label: '状态', width: 120, fixed: 'right' }, { default: ({ row }: { row: typeof rows[number] }) => h(MrrStatusTag, { status: row.state }) }),
      ]),
      h('button', { type: 'button', onClick: () => table.value?.setCurrentRow(rows[1]) }, '选中第二行'),
      h(ElPagination, { 'data-testid': 'normal', 'currentPage': page.value, 'onUpdate:currentPage': (v: number) => page.value = v, 'total': 2000, 'defaultPageSize': 20, 'pagerCount': 5, 'layout': 'total, prev, pager, next, jumper, sizes' }),
      h(ElPagination, { 'data-testid': 'disabled', 'defaultCurrentPage': 2, 'total': 2000, 'defaultPageSize': 20, 'pagerCount': 5, 'disabled': true, 'layout': 'total, prev, pager, next, jumper, sizes' }),
      h(ElPagination, { 'data-testid': 'background', 'background': true, 'defaultCurrentPage': 2, 'total': 2000, 'defaultPageSize': 20, 'pagerCount': 5, 'disabled': true, 'layout': 'prev, pager, next' }),
      h('div', { 'data-testid': 'tags', 'style': 'display:flex;gap:8px;align-items:center' }, [h(ElTag, { size: 'small' }, () => '小标签'), h(ElTag, {}, () => '普通标签'), h(ElTag, { size: 'large' }, () => '大标签'), h(MrrStatusTag, { status: '失败' }), h(MrrStatusTag, { status: '完成' })]),
      h(ElProgress, { 'data-testid': 'normal-progress', 'percentage': 40 }),
      h(ElProgress, { 'data-testid': 'error-progress', 'percentage': 70, 'status': 'exception' }),
      h(ElProgress, { 'data-testid': 'compact-progress', 'percentage': 70, 'status': 'exception', 'class': 'mrr-compact-progress', 'showText': false }),
      h(ElEmpty, { description: '原生空态' }),
      h(AppEmpty, { description: '公共空态', actionText: '恢复数据' }),
      h(AppError, { message: '合成数据加载失败' }),
      h(MrrPageShell, { 'data-testid': 'state-layout' }, () => [
        h(MrrPageHeader, { title: '示例标题', icon: 'i-lucide:files' }),
        ...(['default', 'quiet'] as const).map(appearance => h(MrrDataTablePanel, { appearance, 'data-testid': `state-${appearance}`, 'title': '表格状态对照' }, {
          default: () => [
            h(AppLoading, { rows: 2, cols: 2 }),
            h(ElTable, { data: rows, style: 'width:100%' }, () => [
              h(ElTableColumn, { prop: 'name', label: '名称' }),
              h(ElTableColumn, { prop: 'description', label: '说明' }),
            ]),
          ],
        })),
      ]),
    ])
  },
}).mount('#app')
