import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createApp } from 'vue'
import { useWidgetLongPress } from './useWidgetLongPress'

const actions = { start: vi.fn(() => true), move: vi.fn(() => true), drop: vi.fn(), end: vi.fn() }
let app: ReturnType<typeof createApp>
let drag: ReturnType<typeof useWidgetLongPress>
let source: HTMLElement
let target: HTMLElement
const hit = vi.fn()
const initialHit = Object.getOwnPropertyDescriptor(document, 'elementFromPoint')

function dispatch(to: EventTarget, type: string, payload: object = {}) {
  const event = Object.assign(new Event(type, { bubbles: true, cancelable: true }), payload)
  to.dispatchEvent(event)
  return event
}
function pointer(x = 10, id = 8) {
  return { clientX: x, clientY: 20, pointerId: id, pointerType: 'mouse', button: 0, isPrimary: true }
}
function touch(x: number, id = 8) {
  const t = { clientX: x, clientY: 20, identifier: id }
  return { touches: [t], changedTouches: [t] }
}

beforeEach(() => {
  vi.clearAllMocks()
  vi.useFakeTimers()
  const grid = document.createElement('section')
  document.body.append(grid)
  grid.className = 'dashboard-grid'
  source = grid.appendChild(document.createElement('div'))
  target = grid.appendChild(document.createElement('div'))
  for (const [i, card] of [source, target].entries()) {
    card.dataset.widgetId = i ? 'b' : 'a'
    card.style.transform = 'none'
    card.getBoundingClientRect = () => new DOMRect(i * 100, 0, 100, 100)
  }
  hit.mockReturnValue(target)
  Object.defineProperty(document, 'elementFromPoint', { configurable: true, value: hit })
  app = createApp({
    setup() {
      drag = useWidgetLongPress(actions)
      return () => null
    },
  })
  app.mount(document.createElement('div'))
  source.onpointerdown = event => drag.pointerDown(event, 'a')
  source.ontouchstart = event => drag.touchStart(event, 'a')
})
afterEach(() => {
  app.unmount()
  source.parentElement?.remove()
  if (initialHit) { Object.defineProperty(document, 'elementFromPoint', initialHit) }
  else { Reflect.deleteProperty(document, 'elementFromPoint') }
  vi.useRealTimers()
})

it('coalesces pointer moves, keeps a stable slot and suppresses only the trailing mouse click', () => {
  dispatch(source, 'pointerdown', pointer())
  vi.advanceTimersByTime(349)
  expect(actions.start).not.toHaveBeenCalled()
  vi.advanceTimersByTime(1)
  expect(drag.active.value).toBe(true)
  expect(dispatch(window, 'contextmenu').defaultPrevented).toBe(true)
  expect(dispatch(window, 'pointermove', pointer(130, 7)).defaultPrevented).toBe(false)
  dispatch(window, 'pointermove', pointer(30))
  expect(dispatch(window, 'pointermove', pointer(130)).defaultPrevented).toBe(true)
  vi.advanceTimersByTime(20)
  expect(actions.move).toHaveBeenCalledExactlyOnceWith('b')
  expect(drag.point.value).toEqual({ x: 130, y: 20 })
  dispatch(window, 'pointermove', pointer(131))
  dispatch(window, 'pointerup', pointer(131))
  expect(actions.drop).toHaveBeenCalledExactlyOnceWith('b')
  expect(actions.move).toHaveBeenCalledTimes(1)
  expect(drag.active.value).toBe(false)
  expect(dispatch(window, 'click', { detail: 0 }).defaultPrevented).toBe(false)
  expect(dispatch(window, 'click', { detail: 1 }).defaultPrevented).toBe(true)
  expect(dispatch(window, 'click', { detail: 1 }).defaultPrevented).toBe(false)
})

it('rejects controls, pre-hold scrolling, unmounted cards and refused starts', () => {
  const button = source.appendChild(document.createElement('button'))
  dispatch(button, 'pointerdown', pointer())
  vi.advanceTimersByTime(350)
  dispatch(source, 'pointerdown', pointer())
  dispatch(window, 'pointermove', pointer(21))
  vi.advanceTimersByTime(350)
  expect(actions.start).not.toHaveBeenCalled()
  actions.start.mockReturnValueOnce(false)
  dispatch(source, 'pointerdown', pointer())
  vi.advanceTimersByTime(350)
  expect(drag.active.value).toBe(false)
  dispatch(source, 'pointerdown', pointer())
  source.remove()
  vi.advanceTimersByTime(350)
  target.parentElement?.prepend(source)
  expect(actions.start).toHaveBeenCalledTimes(1)
  expect(actions.drop).not.toHaveBeenCalled()
})

it.each(['blur', 'keydown', 'pointercancel', 'visibilitychange'])('cancels a pending frame on %s', (event) => {
  dispatch(source, 'pointerdown', pointer())
  vi.advanceTimersByTime(350)
  dispatch(window, 'pointermove', pointer(130))
  dispatch(event === 'visibilitychange' ? document : window, event, { key: 'Escape', pointerId: 8 })
  vi.advanceTimersByTime(20)
  expect(actions.move).not.toHaveBeenCalled()
  expect(actions.end).toHaveBeenCalledTimes(1)
  expect(drag.point.value).toBeNull()
})

it('tracks a single touch, cancels multitouch and rejects a drop outside the grid', () => {
  dispatch(source, 'touchstart', touch(10))
  vi.advanceTimersByTime(350)
  dispatch(window, 'touchmove', { ...touch(130), touches: [{}, {}] })
  expect(drag.active.value).toBe(false)
  dispatch(source, 'touchstart', touch(10))
  vi.advanceTimersByTime(350)
  expect(dispatch(window, 'touchmove', touch(130)).defaultPrevented).toBe(true)
  dispatch(window, 'touchend', touch(130, 7))
  expect(actions.drop).not.toHaveBeenCalled()
  hit.mockReturnValue(document.body)
  expect(dispatch(window, 'touchend', touch(250)).defaultPrevented).toBe(true)
  expect(actions.drop).toHaveBeenCalledExactlyOnceWith('')
  expect(actions.end).toHaveBeenCalledTimes(2)
})
