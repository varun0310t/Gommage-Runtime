import { redirect } from 'react-router'

/** What the API answers to the pages, under /website/. The types are its Java records. */

export type WhoIsLooking = { visitor: Visitor | null; gitHub: boolean }

/** keyName is null for a person who signed in with GitHub. */
export type Visitor = { accountName: string; keyName: string | null; managesKeys: boolean }

export type JobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'TIMED_OUT' | 'CANCELLED'
export type FailureReason = 'NON_ZERO_EXIT' | 'OOM_KILLED' | 'SANDBOX_ERROR' | 'WORKER_LOST'

export type Jobs = { jobs: Job[]; page: number; totalPages: number }

export type Job = {
  id: string
  label: string
  status: JobStatus
  failureReason: FailureReason | null
  exitCode: number | null
  createdBy: string | null
  createdAt: string
  durationMs: number | null
}

export type JobDetails = Job & {
  language: string
  cpuMillicores: number
  memoryMb: number
  timeoutSec: number
  code: string
  stdin: string | null
  stdout: string | null
  stderr: string | null
  outputTruncated: boolean
}

export type SessionStatus = 'STARTING' | 'ACTIVE' | 'ENDED'
export type EndReason = 'CLOSED' | 'IDLE_TIMEOUT' | 'MAX_LIFETIME' | 'WORKER_LOST' | 'START_FAILED' | 'CRASHED'

export type Sessions = { sessions: Session[]; page: number; totalPages: number }

export type Session = {
  id: string
  environment: string
  size: string | null
  status: SessionStatus
  endReason: EndReason | null
  limits: { idleTimeoutSec: number }
  createdBy: string | null
  createdAt: string
  endedAt: string | null
}

/** revokedAt is null while the key works. */
export type Key = { name: string; createdAt: string; revokedAt: string | null }

export type NewKey = { name: string; key: string }

/** An answer that is an error. The message is the server's own, if it sent one. */
export class Refused extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

export async function get<T>(path: string): Promise<T> {
  return (await ask(path)).json()
}

/** Sends JSON, or a form for URLSearchParams. */
export function post(path: string, body?: object): Promise<Response> {
  const form = body instanceof URLSearchParams
  return ask(path, {
    method: 'POST',
    headers: { 'X-XSRF-TOKEN': csrfToken(), ...(!form && { 'Content-Type': 'application/json' }) },
    body: form ? body : JSON.stringify(body),
  })
}

async function ask(path: string, request?: RequestInit): Promise<Response> {
  const answer = await fetch(path, request)
  // Not signed in any more. A key that does not work is a 401 too, and the sign-in page says so itself.
  if (answer.status === 401 && path !== '/website/sign-in') throw redirect('/sign-in')
  if (!answer.ok) {
    const problem = await answer.json().catch(() => null)
    throw new Refused(answer.status, problem?.detail ?? `The server answered ${answer.status}`)
  }
  return answer
}

/** From a cookie that a page of another site cannot read. So the server knows that one of ours is asking. */
function csrfToken(): string {
  return document.cookie.match(/(?:^|; )gommage-csrf=([^;]+)/)?.[1] ?? ''
}
