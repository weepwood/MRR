import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import { useDashboardData } from './useDashboardData'

const summary = vi.hoisted(() => vi.fn())
vi.mock('@/api/modules/statistics', () => ({ getStatisticsSummary: summary }))
vi.mock('@/api/modules/system', () => ({ getSystemHealth: vi.fn() }))

describe('首页统计快照', () => {
  it('隐藏时停止计时并取消在途统计，重新显示只恢复一个时钟且忽略迟到结果', async () => {
    vi.useFakeTimers()
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
    const timers = vi.getTimerCount()
    const wrapper = mount({
      setup: () => useDashboardData(() => 1, () => ['statistics']),
      template: '<div />',
    })
    try {
      let finish!: () => void
      summary.mockImplementationOnce(() => new Promise((resolve) => {
        finish = () => resolve({ data: { total: { totalRecords: 17 }, byType: [] } })
      }))
      const pending = wrapper.vm.refresh('statistics')
      const signal = summary.mock.calls[0][0] as AbortSignal
      hidden.mockReturnValue(true)
      document.dispatchEvent(new Event('visibilitychange'))
      expect(signal.aborted).toBe(true)
      expect(vi.getTimerCount()).toBe(timers)
      hidden.mockReturnValue(false)
      document.dispatchEvent(new Event('visibilitychange'))
      document.dispatchEvent(new Event('visibilitychange'))
      expect(vi.getTimerCount()).toBe(timers + 1)
      finish()
      await pending
      expect(wrapper.vm.states.statistics).toEqual({ status: 'idle' })
      expect(summary).toHaveBeenCalledTimes(1)
    }
    finally {
      wrapper.unmount()
      hidden.mockRestore()
      summary.mockReset()
      vi.useRealTimers()
    }
  })

  it.each([401, 403])('临时故障保留上次快照，收到 %i 后清除并可重新读取', async (status) => {
    const epoch = ref(1)
    const wrapper = mount({
      setup: () => useDashboardData(() => epoch.value, () => ['statistics']),
      template: '<div />',
    })
    const clock = vi.spyOn(Date, 'now')
    try {
      const { refresh, states } = wrapper.vm
      summary.mockResolvedValueOnce({ data: { total: { totalRecords: 17 }, byType: [] } })
      await refresh('statistics')
      expect(states.statistics.snapshot?.metrics[0].value).toBe('17')
      clock.mockReturnValue(Date.now() + 600_001)
      summary.mockRejectedValueOnce({ response: { status: 503 } })
      await refresh('statistics')
      expect(states.statistics.snapshot?.metrics[0].value).toBe('17')
      summary.mockRejectedValueOnce(status === 401 ? { code: status } : { response: { status } })
      await refresh('statistics')
      expect(states.statistics).toEqual({ status: 'error' })
      summary.mockResolvedValueOnce({ data: { total: { totalRecords: 28 }, byType: [] } })
      await refresh('statistics')
      expect(states.statistics.snapshot?.metrics[0].value).toBe('28')
    }
    finally {
      clock.mockRestore()
      wrapper.unmount()
      summary.mockReset()
    }
  })
})
