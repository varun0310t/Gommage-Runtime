import { Link, type LoaderFunctionArgs, useLoaderData, useOutletContext, useSearchParams } from 'react-router'
import { Time, useRefresh, useTitle } from './parts.tsx'
import { get, type Job, type Jobs, type Session, type Sessions, type Visitor } from './server.ts'
import { length, result, state } from './words.ts'

export async function loadWork({ url }: LoaderFunctionArgs) {
  const [{ sessions, ...sessionPages }, { jobs, ...jobPages }] = await Promise.all([
    get<Sessions>(`/website/sessions?page=${pageOf('sessions', url.searchParams)}`),
    get<Jobs>(`/website/jobs?page=${pageOf('jobs', url.searchParams)}`),
  ])
  return { sessions, sessionPages, jobs, jobPages }
}

/** Each list has pages of its own, as in /?sessions=1&jobs=2. */
function pageOf(list: string, asked: URLSearchParams): string {
  return encodeURIComponent(asked.get(list) ?? '0')
}

export function Work() {
  const { sessions, sessionPages, jobs, jobPages } = useLoaderData<typeof loadWork>()
  const visitor = useOutletContext<Visitor>()
  const noSessions = sessionPages.totalPages === 0
  const noJobs = jobPages.totalPages === 0
  useTitle('Work')
  useRefresh()

  return (
    <main>
      <h1>Your agents' work</h1>

      <h2 id="sessions">Sessions</h2>
      {noSessions && <p className="faded">None yet. A session is a box that keeps its files from one run to the next.</p>}
      {sessions.length > 0 && (
        <table className="work" aria-labelledby="sessions">
          <thead>
            <tr><th>Environment</th><th>By</th><th>Started</th><th>State</th><th>Lasted</th></tr>
          </thead>
          <tbody>{sessions.map(session => <SessionRow key={session.id} session={session} />)}</tbody>
        </table>
      )}
      <Pages list="sessions" {...sessionPages} />

      <h2 id="jobs">Jobs</h2>
      {noJobs && <p className="faded">None yet. A job is one program, run once in a box of its own.</p>}
      {jobs.length > 0 && (
        <table className="work" aria-labelledby="jobs">
          <thead>
            <tr><th>Code</th><th>By</th><th>Submitted</th><th>Result</th><th>Took</th></tr>
          </thead>
          <tbody>{jobs.map(job => <JobRow key={job.id} job={job} />)}</tbody>
        </table>
      )}
      <Pages list="jobs" {...jobPages} />

      {noSessions && noJobs && visitor.managesKeys && (
        <p><Link to="/keys">Make a key for an agent</Link>, and what it runs shows up here.</p>
      )}
    </main>
  )
}

function SessionRow({ session }: { session: Session }) {
  const bad = ['WORKER_LOST', 'START_FAILED', 'CRASHED'].includes(session.endReason ?? '')
  const end = session.endedAt ? Date.parse(session.endedAt) : Date.now()
  return (
    <tr className={session.endedAt ? 'over' : undefined}>
      <td>{session.environment}{session.size && `, ${session.size}`}</td>
      <td>{session.createdBy ?? '-'}</td>
      <td><Time at={session.createdAt} /></td>
      <td className={bad ? 'bad' : undefined}>{state(session)}</td>
      <td>{length(end - Date.parse(session.createdAt))}</td>
    </tr>
  )
}

function JobRow({ job }: { job: Job }) {
  return (
    <tr>
      <td><Link to={`/jobs/${job.id}`}><code>{job.label}</code></Link></td>
      <td>{job.createdBy ?? '-'}</td>
      <td><Time at={job.createdAt} /></td>
      <td className={wentWrong(job) ? 'bad' : undefined}>{result(job)}</td>
      <td>{job.durationMs !== null && length(job.durationMs)}</td>
    </tr>
  )
}

export function wentWrong({ status }: Job): boolean {
  return status === 'FAILED' || status === 'TIMED_OUT'
}

/** Links to the other pages of one list. The other list stays where it is. */
function Pages({ list, page, totalPages }: { list: 'sessions' | 'jobs'; page: number; totalPages: number }) {
  const [asked] = useSearchParams()

  function to(other: number): string {
    const next = new URLSearchParams(asked)
    next.set(list, String(other))
    return `?${next}#${list}`
  }

  if (totalPages <= 1 && page === 0) return null
  return (
    <p className="pages">
      {page > 0 && <><Link to={to(page - 1)}>Newer</Link>{' '}</>}
      {page + 1 < totalPages && <><Link to={to(page + 1)}>Older</Link>{' '}</>}
      <span className="faded" role="status">page {page + 1} of {totalPages}</span>
    </p>
  )
}
