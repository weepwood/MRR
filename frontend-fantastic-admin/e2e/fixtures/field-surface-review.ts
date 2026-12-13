import { ElButton, ElDatePicker, ElForm, ElFormItem, ElInput, ElInputNumber, ElOption, ElSelect } from 'element-plus'
import { createApp, h, ref } from 'vue'
import MrrDialog from '../../src/components/MrrDialog/index.vue'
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

// Isolated synthetic controls; no product routes, API calls or stored data.
createApp({
  setup() {
    const open = ref(false)
    const choice = ref('A')
    return () => h('main', { style: 'max-width:760px;margin:20px auto;padding:16px;display:grid;gap:12px;background:var(--mrr-card)' }, [
      ...(['small', 'default', 'large'] as const).map(size => h('div', { 'data-geometry-row': size, 'style': 'display:grid;grid-template-columns:repeat(4,minmax(0,1fr));align-items:center;gap:8px' }, [
        h(ElInput, { 'aria-label': `几何输入 ${size}`, 'modelValue': '2026', size, 'clearable': true }),
        h(ElSelect, { 'aria-label': `几何选择 ${size}`, 'modelValue': '2026', size, 'style': 'width:100%' }, () => h(ElOption, { label: '2026', value: '2026' })),
        h(ElDatePicker, { 'aria-label': `几何日期 ${size}`, 'modelValue': '2026-12-09', 'valueFormat': 'YYYY-MM-DD', size, 'style': 'width:100%' }),
        h(ElInputNumber, { 'aria-label': `几何数字 ${size}`, 'modelValue': 2026, size, 'controlsPosition': 'right', 'style': 'width:100%' }),
      ])),
      h(ElInput, { 'aria-label': '普通输入', 'modelValue': '示例' }),
      h(ElInput, { 'aria-label': '原生只读', 'modelValue': '可复制', 'readonly': true }),
      h(ElInput, { 'aria-label': '只读标记', 'modelValue': '可复制', 'readonly': true, 'class': 'mrr-readonly-field' }),
      h(ElInput, { 'aria-label': '只读文本域', 'modelValue': '可复制', 'readonly': true, 'type': 'textarea' }),
      h(ElInput, { 'aria-label': '禁用输入', 'modelValue': '不可编辑', 'disabled': true }),
      h(ElInput, { 'aria-label': '禁用文本域', 'modelValue': '不可编辑', 'disabled': true, 'type': 'textarea' }),
      h(ElInput, { 'aria-label': '组合输入', 'modelValue': 'example' }, { prepend: () => 'https://', append: () => '.com' }),
      h(ElSelect, { 'aria-label': '普通选择', 'modelValue': choice.value, 'onUpdate:modelValue': (v: string) => choice.value = v }, () => [h(ElOption, { label: '选项 A', value: 'A' }), h(ElOption, { label: '选项 B', value: 'B' }), h(ElOption, { label: '不可用选项', value: 'C', disabled: true })]),
      h(ElSelect, { 'aria-label': '禁用选择', 'modelValue': 'A', 'disabled': true }, () => [h(ElOption, { label: '选项 A', value: 'A' })]),
      h(ElInputNumber, { 'aria-label': '禁用数字', 'modelValue': 3, 'disabled': true }),
      h(ElDatePicker, { type: 'daterange', startPlaceholder: '开始日期', endPlaceholder: '结束日期' }),
      h(ElForm, { labelPosition: 'top' }, () => [
        h(ElFormItem, { error: '合成校验错误' }, () => h(ElInput, { 'aria-label': '错误文本域', 'type': 'textarea', 'modelValue': '' })),
        h(ElFormItem, { error: '合成校验错误' }, () => h(ElSelect, { 'aria-label': '错误选择', 'modelValue': '' }, () => [h(ElOption, { label: '选项 A', value: 'A' })])),
        h(ElFormItem, { error: '合成校验错误' }, () => h(ElInputNumber, { 'aria-label': '错误数字', 'modelValue': 3 })),
      ]),
      h(ElInput, { 'aria-label': '独立错误文本域', 'type': 'textarea', 'modelValue': '', 'class': 'account-field-invalid' }),
      h(ElButton, { onClick: () => open.value = true }, () => '打开确认框'),
      h(MrrDialog, { 'modelValue': open.value, 'onUpdate:modelValue': (v: boolean) => open.value = v, 'title': '合成确认框', 'showCancelButton': true }, { default: () => '合成内容' }),
    ])
  },
}).mount('#app')
