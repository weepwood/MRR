// Run manually with the project's Node version. No files, worker or canvas needed.
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { performance } from 'node:perf_hooks'
import process from 'node:process'
import { defaultEnhancement, enhancePixels } from '../src/views/statistics/archive/utils/print-enhancement.ts'

const width = 2480
const height = 3508
const source = new Uint8ClampedArray(width * height * 4)
let seed = 8491
for (let i = 0; i < source.length; i++) {
  seed = (Math.imul(1664525, seed) + 1013904223) >>> 0
  source[i] = seed >>> 24
}

for (const mode of ['gray', 'binary', 'color', 'sauvola']) {
  const settings = { ...defaultEnhancement(), mode, brightness: 4, gamma: 1.2 }
  const samples = []
  let digest
  for (let run = 0; run <= 5; run++) {
    const image = source.slice()
    const start = performance.now()
    enhancePixels(image, width, height, settings)
    const elapsed = performance.now() - start
    const actual = createHash('sha256').update(image).digest('hex')
    if (!run) {
      digest = actual
    }
    else {
      assert.equal(actual, digest, `inconsistent ${mode} output`)
      samples.push(elapsed)
    }
  }
  const medianMs = [...samples].sort((a, b) => a - b)[2]
  console.log(JSON.stringify({ mode, width, height, node: process.version, medianMs, samples, digest }))
}
