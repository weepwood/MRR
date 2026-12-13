import { ElButton, ElButtonGroup, ElCheckbox, ElRadio, ElSlider, ElSwitch } from 'element-plus'
import { createApp, h, ref } from 'vue'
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

createApp({
  setup() {
    const checked = ref(false)
    const on = ref(false)
    const slider = ref(40)
    return () => h('main', { style: 'max-width:680px;margin:24px auto;padding:16px;display:grid;gap:16px;background:var(--mrr-card)' }, [
      h('div', { 'data-testid': 'outline-variants', 'style': 'display:flex;flex-wrap:wrap;gap:8px' }, [h(ElButton, {}, () => '默认描边'), ...(['primary', 'success', 'warning', 'danger', 'info'] as const).map(type => h(ElButton, { type, plain: true }, () => type)), h(ElButton, { text: true }, () => '文字操作'), h(ElButton, { type: 'primary', link: true }, () => '链接操作'), h(ElButton, { type: 'primary' }, () => '主要操作')]),
      h('div', { 'data-testid': 'buttons' }, [
        h(ElButton, { type: 'primary', plain: true, disabled: true }, () => '禁用描边'),
        h(ElButton, { type: 'primary', link: true, disabled: true }, () => '禁用链接'),
        h(ElButton, { text: true, disabled: true }, () => '禁用文字'),
      ]),
      h(ElButtonGroup, { 'data-testid': 'single' }, () => h(ElButton, {}, () => '单按钮')),
      h(ElButtonGroup, { 'data-testid': 'joined', 'class': 'mrr-joined-buttons' }, () => ['前', '中', '后'].map(label => h(ElButton, {}, () => label))),
      h(ElCheckbox, { 'modelValue': checked.value, 'onUpdate:modelValue': (v: boolean) => checked.value = v }, () => '可选复选'),
      h(ElCheckbox, { modelValue: true, disabled: true }, () => '禁用已选复选'),
      h(ElRadio, { modelValue: 'a', value: 'a', disabled: true }, () => '禁用已选单选'),
      h(ElSwitch, { 'aria-label': '可用开关', 'modelValue': on.value, 'onUpdate:modelValue': (v: boolean) => on.value = v }),
      h(ElSwitch, { 'aria-label': '紧凑开关', 'size': 'small', 'modelValue': false }),
      h(ElSwitch, { 'aria-label': '大号开关', 'size': 'large', 'modelValue': true }),
      h(ElCheckbox, { modelValue: false, indeterminate: true }, () => '半选复选'),
      h(ElSwitch, { 'aria-label': '禁用开启', 'modelValue': true, 'disabled': true, 'inlinePrompt': true, 'activeText': '开启', 'inactiveText': '关闭' }),
      h(ElSwitch, { 'aria-label': '禁用关闭', 'modelValue': false, 'disabled': true, 'inlinePrompt': true, 'activeText': '开启', 'inactiveText': '关闭' }),
      h(ElSlider, { 'aria-label': '普通滑块', 'modelValue': slider.value, 'onUpdate:modelValue': (v: number) => slider.value = v, 'showTooltip': false }),
      h(ElSlider, { 'aria-label': '禁用滑块', 'modelValue': 40, 'disabled': true, 'showTooltip': false }),
    ])
  },
}).mount('#app')
