import assert from 'node:assert/strict'
import { test } from 'node:test'
import { ago, exactly, length, result, state } from './words.ts'

process.env.TZ = 'Asia/Kolkata'
const NOW = Date.parse('2026-12-29T14:03:20Z')
const MINUTE = 60
const HOUR = 60 * MINUTE
const DAY = 24 * HOUR

test('a time is how long ago it was', () => {
  const words: [seconds: number, words: string][] = [
    [-2, 'just now'], [59, 'just now'], [MINUTE, '1 min ago'], [HOUR - 1, '59 min ago'], [HOUR, '1 h ago'],
    [DAY - 1, '23 h ago'], [DAY, '1 day ago'], [2 * DAY, '2 days ago'], [30 * DAY - 1, '29 days ago'],
    [30 * DAY, '29 Nov 2026'],
  ]
  for (const [seconds, expected] of words) {
    assert.equal(ago(new Date(NOW - seconds * 1000).toISOString(), NOW), expected)
  }
})

test('the exact time is the one on the wall of whoever looks', () => {
  assert.equal(exactly(new Date(NOW).toISOString()), '29 Dec 2026, 19:33')
})

test('a length of time is rounded', () => {
  const words: [ms: number, words: string][] = [
    [-500, '0.0 s'], [44, '0.0 s'], [250, '0.3 s'], [9_900, '9.9 s'], [10_900, '10 s'], [59_999, '59 s'],
    [90_000, '1 min'], [3_599_000, '59 min'], [3_600_000, '1 h'], [3_900_000, '1 h 5 min'], [93_600_000, '26 h'],
  ]
  for (const [ms, expected] of words) {
    assert.equal(length(ms), expected)
  }
})

test('a job that failed says why', () => {
  assert.equal(result({ status: 'SUCCEEDED', failureReason: null, exitCode: 0 }), 'ok')
  assert.equal(result({ status: 'FAILED', failureReason: 'NON_ZERO_EXIT', exitCode: 3 }), 'exit 3')
  assert.equal(result({ status: 'FAILED', failureReason: 'OOM_KILLED', exitCode: null }), 'out of memory')
})

test('a session that is over says why', () => {
  const limits = { idleTimeoutSec: 600 }
  assert.equal(state({ status: 'ACTIVE', endReason: null, limits }), 'running')
  assert.equal(state({ status: 'ENDED', endReason: 'CLOSED', limits }), 'closed')
  assert.equal(state({ status: 'ENDED', endReason: 'IDLE_TIMEOUT', limits }), 'unused for 10 min')
})
