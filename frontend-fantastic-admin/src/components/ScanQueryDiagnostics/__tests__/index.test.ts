import { flushPromises, mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import ScanQueryDiagnostics from '../index.vue'

const api = vi.hoisted(() => ({ diagnoseQuery: vi.fn() }))
vi.mock('@/api/modules/query-diagnostics', () => api)
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'synthetic' }) }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => false }) }))

it('shows a bypassed cache as a warning with its own cache status', async () => {
  api.diagnoseQuery.mockResolvedValue({
    data: {
      readOnly: true,
      steps: [{
        code: 'CACHE',
        status: 'BYPASSED',
        message: '缓存失效异常',
        details: { hit: false, bypassed: true },
        durationMs: 0,
      }],
    },
  })
  const wrapper = mount(ScanQueryDiagnostics, {
    props: { bah: '123', sjh: '', requestId: '', modelValue: false },
    global: {
      stubs: {
        'MrrDialog': { template: '<section><slot /></section>' },
        'el-button': true,
      },
    },
  })
  try {
    await wrapper.setProps({ modelValue: true })
    await flushPromises()
    expect(wrapper.get('.step-status').text()).toBe('缓存已绕过')
    expect(wrapper.get('.step-facts dd').text()).toBe('已绕过')
  }
  finally {
    wrapper.unmount()
  }
})
