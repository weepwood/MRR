import { expect, it, vi } from 'vitest'
import { effectScope, reactive } from 'vue'
import { setArchiveAccessMode } from '@/utils/archive-access-mode'
import { useArchiveAccessScope } from '../useArchiveAccessScope'

it('会话、访问模式和能力同步失效，外调票据独立于内部账号', () => {
  const scope = effectScope()
  const state = reactive({ epoch: 1, verified: true, search: true, read: true, zip: true, pdf: true })
  const clear = vi.fn()
  const zip = vi.fn()
  const pdf = vi.fn()
  try {
    const access = scope.run(() => useArchiveAccessScope(() => ({ ...state }), { clear, zip, pdf }))!
    expect(access.showSelectionStatus.value).toBe(true)
    state.pdf = false
    expect(pdf).toHaveBeenCalledTimes(1)
    expect(zip).not.toHaveBeenCalled()
    state.zip = false
    expect(zip).toHaveBeenCalledTimes(1)
    expect(clear).not.toHaveBeenCalled()
    state.read = false
    state.epoch++
    expect(clear).toHaveBeenCalledTimes(2)
    setArchiveAccessMode('archive-legacy')
    expect(access.showSelectionStatus.value).toBe(false)
    expect(access.isExternalTicketMode.value).toBe(false)
    setArchiveAccessMode('external-ticket')
    expect(access.isExternalTicketMode.value).toBe(true)
    zip.mockClear()
    pdf.mockClear()
    state.zip = true
    state.pdf = true
    state.epoch++
    state.zip = false
    state.pdf = false
    expect(zip).not.toHaveBeenCalled()
    expect(pdf).not.toHaveBeenCalled()
    expect(clear).toHaveBeenCalledTimes(4)
    setArchiveAccessMode('internal')
    expect(clear).toHaveBeenCalledTimes(5)
  }
  finally { scope.stop(); setArchiveAccessMode('internal') }
})
