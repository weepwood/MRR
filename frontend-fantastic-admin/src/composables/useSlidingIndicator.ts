import { nextTick, onBeforeUnmount, onMounted } from 'vue'

type TrackGetter = () => HTMLElement | null | undefined
type SelectedGetter = (track: HTMLElement) => HTMLElement | null
interface SlidingIndicatorOptions { observeTrack?: boolean }

/**
 * Keep one shared selection surface aligned with its active item.
 * The track must be positioned and the selected item must use it as offsetParent.
 * Initial layout and resize corrections are silent; only user-driven changes animate.
 */
export function useSlidingIndicator(
  getTrack: TrackGetter,
  getSelected: SelectedGetter,
  options: SlidingIndicatorOptions = {},
) {
  let disposed = false
  let resizeObserver: ResizeObserver | undefined
  let observedTrack: HTMLElement | null = null
  let observedSelected: HTMLElement | null = null
  let pendingSelected: HTMLElement | null = null
  let pendingAnimate = false
  const initialObservations = new WeakSet<Element>()
  let placeFrame = 0
  let releaseFrame = 0

  function releaseStill(track: HTMLElement) {
    if (releaseFrame) { cancelAnimationFrame(releaseFrame) }
    if (typeof requestAnimationFrame === 'undefined') {
      track.removeAttribute('data-indicator-still')
      return
    }
    releaseFrame = requestAnimationFrame(() => {
      if (track.isConnected) { track.removeAttribute('data-indicator-still') }
      releaseFrame = 0
    })
  }

  function syncObserver(track: HTMLElement, selected: HTMLElement | null) {
    if (!resizeObserver) { return }
    if (options.observeTrack !== false && observedTrack !== track) {
      if (observedTrack) { resizeObserver.unobserve(observedTrack) }
      initialObservations.add(track)
      resizeObserver.observe(track)
      observedTrack = track
    }
    if (observedSelected !== selected) {
      if (observedSelected) { resizeObserver.unobserve(observedSelected) }
      if (selected) {
        initialObservations.add(selected)
        resizeObserver.observe(selected)
      }
      observedSelected = selected
    }
  }

  function handleObservedResize(entries: ResizeObserverEntry[]) {
    if (disposed) { return }
    // Consume every initial observation, even when an earlier entry resized.
    let hasResized = false
    for (const entry of entries) {
      if (!initialObservations.delete(entry.target)) { hasResized = true }
    }
    if (pendingSelected && pendingSelected.offsetWidth > 0 && entries.some(entry => entry.target === pendingSelected)) {
      const animate = pendingAnimate
      pendingSelected = null
      pendingAnimate = false
      place(animate)
      return
    }
    if (hasResized) { place(false) }
  }

  function place(animate: boolean) {
    if (disposed) { return }
    const track = getTrack()
    if (!track) { return }
    const selected = getSelected(track)
    if (!selected) {
      track.style.setProperty('--mrr-indicator-width', '0px')
      track.removeAttribute('data-indicator-ready')
      track.removeAttribute('data-indicator-still')
      pendingSelected = null
      pendingAnimate = false
      syncObserver(track, null)
      return
    }

    syncObserver(track, selected)
    if (selected.offsetWidth <= 0) {
      pendingSelected = selected
      pendingAnimate = animate
      return
    }
    pendingSelected = null
    pendingAnimate = false

    const shouldAnimate = animate && track.hasAttribute('data-indicator-ready')
    if (shouldAnimate) { track.removeAttribute('data-indicator-still') }
    else { track.setAttribute('data-indicator-still', '') }

    track.style.setProperty('--mrr-indicator-left', `${selected.offsetLeft}px`)
    track.style.setProperty('--mrr-indicator-width', `${selected.offsetWidth}px`)
    track.setAttribute('data-indicator-ready', '')

    if (!shouldAnimate) { releaseStill(track) }
  }

  function schedulePlace(animate: boolean) {
    if (disposed) { return }
    if (placeFrame) { cancelAnimationFrame(placeFrame) }
    if (typeof requestAnimationFrame === 'undefined') {
      place(animate)
      return
    }
    placeFrame = requestAnimationFrame(() => {
      placeFrame = 0
      place(animate)
    })
  }

  function refresh(animate = true) {
    if (!disposed) { void nextTick(() => schedulePlace(animate)) }
  }

  function handleResize() {
    refresh(false)
  }

  onMounted(() => {
    void nextTick(() => {
      if (disposed) { return }
      if (typeof ResizeObserver !== 'undefined') {
        resizeObserver = new ResizeObserver(handleObservedResize)
      }
      window.addEventListener('resize', handleResize, { passive: true })
      schedulePlace(false)
    })
  })

  onBeforeUnmount(() => {
    disposed = true
    resizeObserver?.disconnect()
    window.removeEventListener('resize', handleResize)
    if (placeFrame) { cancelAnimationFrame(placeFrame) }
    if (releaseFrame) { cancelAnimationFrame(releaseFrame) }
  })

  return { refresh }
}
