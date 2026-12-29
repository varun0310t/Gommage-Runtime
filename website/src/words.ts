import type { EndReason, FailureReason, Job, JobStatus, Session, SessionStatus } from './server.ts'

/** What the pages say instead of a status, a time or a number of milliseconds. */

export const JOB_STATUS: Record<JobStatus, string> = {
  QUEUED: 'waiting',
  RUNNING: 'running',
  SUCCEEDED: 'ok',
  FAILED: 'failed',
  TIMED_OUT: 'timed out',
  CANCELLED: 'cancelled',
}

export const FAILURE_REASON: Record<FailureReason, string> = {
  NON_ZERO_EXIT: 'exit',
  OOM_KILLED: 'out of memory',
  SANDBOX_ERROR: 'sandbox failed',
  WORKER_LOST: 'worker lost',
}

export const SESSION_STATUS: Record<SessionStatus, string> = {
  STARTING: 'starting',
  ACTIVE: 'running',
  ENDED: 'ended',
}

export const END_REASON: Record<EndReason, string> = {
  CLOSED: 'closed',
  IDLE_TIMEOUT: 'unused for',
  MAX_LIFETIME: 'time was up',
  WORKER_LOST: 'worker lost',
  START_FAILED: 'did not start',
  CRASHED: 'crashed',
}

/** Such as "ok", "exit 1" or "out of memory". */
export function result(job: Pick<Job, 'status' | 'failureReason' | 'exitCode'>): string {
  if (!job.failureReason) return JOB_STATUS[job.status]
  const reason = FAILURE_REASON[job.failureReason]
  return job.failureReason === 'NON_ZERO_EXIT' ? `${reason} ${job.exitCode}` : reason
}

/** Such as "running", "closed" or "unused for 10 min". */
export function state(session: Pick<Session, 'status' | 'endReason' | 'limits'>): string {
  if (!session.endReason) return SESSION_STATUS[session.status]
  const reason = END_REASON[session.endReason]
  return session.endReason === 'IDLE_TIMEOUT' ? `${reason} ${length(session.limits.idleTimeoutSec * 1000)}` : reason
}

/** Such as "0.4 s", "35 min" or "1 h 5 min". */
export function length(ms: number): string {
  const seconds = Math.max(0, ms / 1000)
  if (seconds < 10) return `${seconds.toFixed(1)} s`
  if (seconds < 60) return `${Math.floor(seconds)} s`
  const minutes = Math.floor(seconds / 60)
  if (minutes < 60) return `${minutes} min`
  return `${Math.floor(minutes / 60)} h` + (minutes % 60 ? ` ${minutes % 60} min` : '')
}

/** Such as "5 min ago". After a month it is the day. */
export function ago(at: string, now = Date.now()): string {
  const minutes = Math.floor((now - Date.parse(at)) / 60_000)
  if (minutes < 1) return 'just now'
  if (minutes < 60) return `${minutes} min ago`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours} h ago`
  const days = Math.floor(hours / 24)
  if (days < 30) return days === 1 ? '1 day ago' : `${days} days ago`
  return new Date(at).toLocaleDateString('en-GB', { dateStyle: 'medium' })
}

/** Such as "29 Dec 2026, 14:03", where the reader is. */
export function exactly(at: string): string {
  return new Date(at).toLocaleString('en-GB', { dateStyle: 'medium', timeStyle: 'short' })
}
