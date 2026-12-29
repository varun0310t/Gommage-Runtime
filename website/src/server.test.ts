import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { END_REASON, FAILURE_REASON, JOB_STATUS, SESSION_STATUS } from './words.ts'

/** What has to be the same here and in the Java code. TypeScript does not see that code, so nothing else would notice. */

test('there are words for everything the API can say', () => {
  assert.deepEqual(Object.keys(JOB_STATUS), constantsOf('job/JobStatus'))
  assert.deepEqual(Object.keys(FAILURE_REASON), constantsOf('job/FailureReason'))
  assert.deepEqual(Object.keys(SESSION_STATUS), constantsOf('session/SessionStatus'))
  assert.deepEqual(Object.keys(END_REASON), constantsOf('session/SessionEndReason'))
})

/** Or a page works until someone reloads it. */
test('the API knows the address of every page', () => {
  const ours = all(/path: '([^']+)', element/g, read('main.tsx')).map(path => path.replace(':id', '{id}'))
  const theirs = all(/"(\/[^"*]*)"/g, read('../../api-service/src/main/java/io/gommage/api/website/PagesController.java'))
  assert.ok(ours.includes('/jobs/{id}'))
  assert.deepEqual(theirs.sort(), ours.sort())
})

function constantsOf(javaEnum: string): string[] {
  const code = read(`../../common/src/main/java/io/gommage/common/${javaEnum}.java`).replace(/\/\*[\s\S]*?\*\//g, '')
  return all(/\w+/g, code.match(/enum \w+ \{([\w\s,]+)/)![1])
}

function all(pattern: RegExp, text: string): string[] {
  return [...text.matchAll(pattern)].map(found => found[1] ?? found[0])
}

function read(file: string): string {
  return readFileSync(new URL(file, import.meta.url), 'utf8')
}
