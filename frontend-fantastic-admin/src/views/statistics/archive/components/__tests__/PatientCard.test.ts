import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import PatientCard from '../PatientCard.vue'

const global = { directives: { loading: {} }, stubs: { FaIcon: true } }

describe('patient read observation', () => {
  it('renders distinct compact empty states without placeholder patient fields', async () => {
    const wrapper = mount(PatientCard, { props: { readState: 'unlinked' }, global })
    for (const [readState, message] of [
      ['unlinked', '尚无患者外键关联'],
      ['review', '住院关系待核实'],
      ['unavailable', '患者信息暂不可用'],
      ['restricted', '当前账号无患者信息读取权限'],
    ] as const) {
      await wrapper.setProps({ readState })
      expect(wrapper.get('[role="status"]').text()).toContain(message)
      expect(wrapper.find('.patient-card-body').exists()).toBe(false)
    }
    await wrapper.setProps({ readState: 'idle' })
    expect(wrapper.find('section').exists()).toBe(false)
    wrapper.unmount()
  })

  it('labels historical matches while keeping existing patient fields', async () => {
    const wrapper = mount(PatientCard, { props: { patient: { name: 'Synthetic', bah: '123' }, readState: 'legacy' }, global })
    expect(wrapper.text()).toContain('Synthetic')
    expect(wrapper.get('[role="status"]').text()).toContain('住院关联未确认')
    await wrapper.setProps({ readState: 'linked' })
    expect(wrapper.text()).toContain('Synthetic')
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    wrapper.unmount()
  })
})
