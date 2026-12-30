// @vitest-environment node
// Use the platform's Fetch and ReadableStream implementations for cancellation and byte boundaries.
import { afterEach, expect, it, vi } from 'vitest'
import { decodePreviewText, inlinePreviewKind, inlinePreviewLimit, readSignedPreviewText } from './inline-preview'

const url = new URL('https://archive.invalid/demo.txt')
const { signal } = new AbortController()
const limit = inlinePreviewLimit.text

afterEach(() => vi.unstubAllGlobals())

it('ignores directories and unsupported extensions even with image-like names', () => {
  const file = { name: 'demo.TiFf', size: 12, directory: false }
  expect(inlinePreviewKind(file)).toBe('image')
  expect(inlinePreviewKind({ ...file, name: 'data.YmL' })).toBe('text')
  expect(inlinePreviewKind({ ...file, directory: true })).toBeUndefined()
  expect(inlinePreviewKind({ ...file, name: 'demo.png.zip' })).toBeUndefined()
})

it('handles UTF-8 and GB18030, rejecting malformed and binary bytes', () => {
  expect(decodePreviewText(new TextEncoder().encode('检查'))).toBe('检查')
  expect(decodePreviewText(Uint8Array.of(0xD6, 0xD0))).toBe('中')
  expect(() => decodePreviewText(Uint8Array.of(0xFF))).toThrow()
  expect(() => decodePreviewText(Uint8Array.of(65, 0, 66))).toThrow('Binary preview')
})

it('reads split UTF-8 sequences without sending credentials or keeping a stream lock', async () => {
  const bytes = new TextEncoder().encode('本地')
  const body = new ReadableStream({
    start(controller) {
      controller.enqueue(bytes.slice(0, 1))
      controller.enqueue(bytes.slice(1))
      controller.close()
    },
  })
  const fetch = vi.fn().mockResolvedValue(new Response(body))
  vi.stubGlobal('fetch', fetch)
  await expect(readSignedPreviewText(url, signal)).resolves.toBe('本地')
  expect(body.locked).toBe(false)
  expect(fetch).toHaveBeenCalledWith(url, { signal, credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer' })
})

it.each([true, false])('cancels oversized content with declared length %s', async (declared) => {
  const cancel = vi.fn()
  const body = new ReadableStream({
    start(controller) {
      controller.enqueue(new Uint8Array(limit))
      controller.enqueue(Uint8Array.of(65))
    },
    cancel,
  })
  const headers = { 'content-length': String(declared ? limit + 1 : 1) }
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(body, { headers })))
  await expect(readSignedPreviewText(url, signal)).rejects.toThrow(RangeError)
  expect(cancel).toHaveBeenCalledOnce()
  expect(body.locked).toBe(false)
})

it('distinguishes no content, missing streams and denied requests', async () => {
  vi.stubGlobal('fetch', vi.fn()
    .mockResolvedValueOnce(new Response(null, { status: 204 }))
    .mockResolvedValueOnce(new Response(null))
    .mockResolvedValueOnce(new Response('private-detail', { status: 403 })))
  await expect(readSignedPreviewText(url, signal)).resolves.toBe('')
  await expect(readSignedPreviewText(url, signal)).rejects.toThrow('Preview stream unavailable')
  await expect(readSignedPreviewText(url, signal)).rejects.toThrow('Preview request failed')
})
