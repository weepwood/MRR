import { ElButton, ElDialog, ElDrawer, ElDropdown, ElDropdownItem, ElDropdownMenu, ElPopover } from 'element-plus'
import { createApp, h, ref } from 'vue'
import MrrDialog from '../../src/components/MrrDialog/index.vue'
import MrrDrawer from '../../src/components/MrrDrawer/index.vue'
import MrrTableActions from '../../src/components/MrrTableActions/index.vue'
import MrrTooltip from '../../src/components/MrrTooltip/index.vue'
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
document.documentElement.dataset.motion = params.get('motion') === 'on' ? 'on' : 'off'
applyThemePalette(document.documentElement, params.get('palette'), scheme)

createApp({
  setup() {
    const native = ref(false)
    const wrapped = ref(false)
    const dialog = ref(false)
    const nativeDialog = ref(false)
    const selectedAction = ref('未执行')
    // Model-driven interruption, not a click through the modal mask.
    window.addEventListener('mrr-review-toggle', (event) => {
      const { target, open } = (event as CustomEvent<{ target: string, open: boolean }>).detail
      const model = ({ native, wrapped, dialog, nativeDialog } as Record<string, typeof native>)[target]
      if (model) { model.value = open }
    })
    return () => h('main', { style: 'max-width:680px;margin:24px auto;padding:16px;display:grid;gap:16px;background:var(--mrr-card)' }, [
      h(ElButton, { onClick: () => native.value = true }, () => '打开原生抽屉'),
      h(ElButton, { onClick: () => wrapped.value = true }, () => '打开封装抽屉'),
      h(ElButton, { onClick: () => dialog.value = true }, () => '打开封装弹窗'),
      h(ElButton, { onClick: () => nativeDialog.value = true }, () => '打开原生弹窗'),
      h(ElDropdown, { trigger: 'click' }, { default: () => h(ElButton, {}, () => '打开菜单'), dropdown: () => h(ElDropdownMenu, {}, () => [h(ElDropdownItem, {}, () => '菜单选项'), h(ElDropdownItem, { disabled: true }, () => '不可用菜单')]) }),
      h(ElPopover, { trigger: 'click', width: 300, placement: 'bottom', effect: 'light' }, { reference: () => h(ElButton, {}, () => '打开气泡'), default: () => h('p', {}, '合成气泡内容') }),
      h(MrrTooltip, { content: '合成提示内容', showAfter: 300 }, () => h(ElButton, {}, () => '提示触发器')),
      h(MrrTableActions, {
        actions: [
          { key: 'view', label: '合成查看', icon: 'i-lucide:eye' },
          { key: 'remove', label: '合成删除', icon: 'i-lucide:trash-2', disabled: true, disabledReason: '合成记录不可删除' },
        ],
        maxInline: 2,
        onSelect: (key: string) => { selectedAction.value = key },
      }),
      h('output', { 'data-testid': 'table-action-result' }, selectedAction.value),
      h(ElDrawer, { 'modelValue': native.value, 'onUpdate:modelValue': (v: boolean) => native.value = v, 'title': '原生抽屉示例', 'size': '460px', 'appendToBody': true, 'destroyOnClose': true }, { default: () => h('div', { style: 'min-height:110vh' }, '合成抽屉内容'), footer: () => h(ElButton, { onClick: () => native.value = false }, () => '完成') }),
      h(MrrDialog, { 'modelValue': dialog.value, 'onUpdate:modelValue': (v: boolean) => dialog.value = v, 'title': '封装弹窗示例', 'showCancelButton': true }, { default: () => h('p', {}, '合成弹窗内容') }),
      h(ElDialog, { 'modelValue': nativeDialog.value, 'onUpdate:modelValue': (v: boolean) => nativeDialog.value = v, 'title': '原生弹窗示例', 'appendToBody': true, 'destroyOnClose': true }, { default: () => h('p', {}, '合成弹窗内容') }),
      h(MrrDrawer, { 'modelValue': wrapped.value, 'onUpdate:modelValue': (v: boolean) => wrapped.value = v, 'title': '封装抽屉示例', 'description': '用于测试的长说明文字，不能和关闭按钮发生重叠。', 'showCancelButton': true }, { default: () => h('p', {}, '合成抽屉内容') }),
    ])
  },
}).mount('#app')
