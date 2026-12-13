import { mount } from '@vue/test-utils'
import { afterEach, expect, it } from 'vitest'
import { nextTick } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { actionDialog, ActionDialogCancelled, cancelActionDialogs, currentActionDialog } from './index'
import Host from './index.vue'

const stubs = {
  'MrrDialog': {
    props: ['modelValue', 'title'],
    emits: ['update:modelValue', 'closed', 'opened'],
    template: '<section :data-title="title"><slot /><slot name="footer" /></section>',
  },
  'el-button': { template: '<button><slot /></button>' },
  'el-input': { props: ['modelValue'], emits: ['update:modelValue'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
}
afterEach(cancelActionDialogs)

it('按队列顺序等待实际关闭后才完成请求，输入不跨弹窗复用', async () => {
  const host = mount(Host, { global: { stubs } })
  try {
    const first = actionDialog.prompt('第一项', '旧请求')
    const second = actionDialog.prompt('第二项', '新请求')
    await nextTick()
    await host.get('input').setValue('first')
    await host.findAll('button').at(-1)!.trigger('click')
    const dialog = host.getComponent(MrrDialog)
    expect(dialog.props('modelValue')).toBe(false)
    expect(currentActionDialog.value?.title).toBe('旧请求')
    dialog.vm.$emit('closed')
    await expect(first).resolves.toEqual({ value: 'first' })
    await nextTick()
    expect(host.getComponent(MrrDialog).props('title')).toBe('新请求')
    expect(host.get('input').element.value).toBe('')
    await host.get('input').setValue('second')
    await host.findAll('button').at(-1)!.trigger('click')
    host.getComponent(MrrDialog).vm.$emit('closed')
    await expect(second).resolves.toEqual({ value: 'second' })
  }
  finally { host.unmount() }
})

it('取消会话队列后旧关闭回调不能确认替换会话的新请求', async () => {
  const host = mount(Host, { global: { stubs } })
  try {
    const old = expect(actionDialog.prompt('旧会话输入', '旧确认')).rejects.toBeInstanceOf(ActionDialogCancelled)
    const queued = expect(actionDialog.confirm('旧队列', '旧队列')).rejects.toBeInstanceOf(ActionDialogCancelled)
    await nextTick()
    await host.get('input').setValue('old-secret')
    await host.findAll('button').at(-1)!.trigger('click')
    const staleClosed = host.getComponent(MrrDialog).vm.$.vnode.props?.onClosed as () => void
    cancelActionDialogs()
    await Promise.all([old, queued])
    const replacement = actionDialog.prompt('新会话输入', '新确认')
    await nextTick()
    staleClosed()
    expect(currentActionDialog.value?.title).toBe('新确认')
    expect(host.get('input').element.value).toBe('')
    await host.get('input').setValue('fresh')
    await host.findAll('button').at(-1)!.trigger('click')
    host.getComponent(MrrDialog).vm.$emit('closed')
    await expect(replacement).resolves.toEqual({ value: 'fresh' })
  }
  finally { host.unmount() }
})

it('外部取消立即移除确认面板，不等待旧退场事件', async () => {
  const host = mount(Host, { global: { stubs } })
  try {
    const cancelled = expect(actionDialog.confirm('即将失效', '确认')).rejects.toBeInstanceOf(ActionDialogCancelled)
    await nextTick()
    expect(host.findComponent(MrrDialog).exists()).toBe(true)
    cancelActionDialogs()
    await cancelled
    await nextTick()
    expect(host.findComponent(MrrDialog).exists()).toBe(false)
  }
  finally { host.unmount() }
})
