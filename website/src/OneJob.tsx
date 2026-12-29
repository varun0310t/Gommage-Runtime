import { type LoaderFunctionArgs, useLoaderData } from 'react-router'
import { Time, useRefresh, useTitle } from './parts.tsx'
import { get, type JobDetails } from './server.ts'
import { length, result } from './words.ts'
import { wentWrong } from './Work.tsx'

export function loadJob({ params }: LoaderFunctionArgs) {
  return get<JobDetails>(`/website/jobs/${encodeURIComponent(params.id!)}`)
}

export function OneJob() {
  const job = useLoaderData() as JobDetails
  const over = job.status !== 'QUEUED' && job.status !== 'RUNNING'
  useTitle(`Job ${job.label}`)
  useRefresh(!over)

  return (
    <main>
      <h1>
        <span className={wentWrong(job) ? 'bad' : undefined}>{result(job)}</span>
        {job.durationMs !== null && ` after ${length(job.durationMs)}`}
      </h1>
      <p>
        A {job.language} job{job.createdBy && ` by ${job.createdBy}`}, submitted <Time at={job.createdAt} />, with up
        to {job.cpuMillicores / 1000} CPU, {job.memoryMb} MB and {job.timeoutSec} s.
        {!over && ' What it prints shows up here when it is over.'}
      </p>

      <Text title="Code">{job.code}</Text>
      {job.stdin && <Text title="Input">{job.stdin}</Text>}
      {over && (
        <>
          <Text title="Output" ifEmpty="It printed nothing.">{job.stdout}</Text>
          {job.stderr && <Text title="Errors">{job.stderr}</Text>}
          {job.outputTruncated && <p className="faded">It printed more than is kept, so the end is missing.</p>}
        </>
      )}
    </main>
  )
}

/** It can be long, so it scrolls in a box of its own, also with the keyboard. */
function Text({ title, children, ifEmpty }: { title: string; children: string | null; ifEmpty?: string }) {
  const id = title.toLowerCase()
  return (
    <>
      <h2 id={id}>{title}</h2>
      {children ? <pre tabIndex={0} role="region" aria-labelledby={id}>{children}</pre> : <p className="faded">{ifEmpty}</p>}
    </>
  )
}
