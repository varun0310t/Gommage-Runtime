# Gommage-Runtime
Gommage-Runtime is a distributed runtime that runs untrusted code from AI agents inside isolated, resource-limited Docker containers and streams the output back

## Running it locally

You need Java 25 and Docker. Each line that starts a service keeps running, so use one terminal per service.

```bash
docker compose up -d                              # PostgreSQL and Kafka
docker build -t sandbox-python images/python      # runtime image for Python jobs
./gradlew :api-service:bootRun                    # API on http://localhost:8080
./gradlew :worker-service:bootRun                 # a worker, which runs the jobs
```

To run a second worker on the same machine, give it its own name: `GOMMAGE_WORKER_ID=worker-2 ./gradlew :worker-service:bootRun`.

Run the tests with `./gradlew build`. They start their own PostgreSQL and Kafka containers and run real jobs in containers, so Docker must be running. The build also builds the `sandbox-python` image.

## Running a job

```bash
curl -X POST localhost:8080/api/v1/jobs -H 'Content-Type: application/json' \
  -d '{"language": "python", "code": "print(\"hello\")"}'
# {"id":"<job id>","status":"QUEUED"}

curl localhost:8080/api/v1/jobs/<job id>
# {"status":"SUCCEEDED","exitCode":0,"stdout":"hello\n", ...}

curl -X POST localhost:8080/api/v1/jobs/<job id>/cancel    # stops a queued or running job
```

### Watching the output live

```bash
curl -N localhost:8080/api/v1/jobs/<job id>/stream
```

The answer is a stream of [Server-Sent Events](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events) that stays open while the job runs:

```
id:1
event:stdout
data:{"text":"tick 1\n"}

id:2
event:stderr
data:{"text":"a warning\n"}

event:done
data:{"status":"SUCCEEDED","failureReason":null,"exitCode":0,"durationMs":3012,"outputTruncated":false}
```

- `stdout` and `stderr` events carry the output piece by piece, as the job produces it.
- `done` is always the last event. After it the server closes the connection.
- A client that connects while the job is running first gets everything the job has printed so far.
- A client whose connection dropped can connect again with the header `Last-Event-ID: <id of the last event it got>` and the stream goes on from there.
- A job that has already ended answers at once with its whole output and `done`.
- Lines that start with `:` are keep-alives and can be ignored.

The live stream is best effort. If a piece gets lost on the way, the stream still ends with `done`, and `GET /api/v1/jobs/<job id>` always has the complete output.

A job goes from `QUEUED` to `RUNNING` to one of `SUCCEEDED`, `FAILED` or `TIMED_OUT`, or to `CANCELLED` if it is cancelled before it finishes. Each job runs in its own container with no network, a read-only filesystem, an unprivileged user, and limits on memory, CPU, processes and time. The container is removed when the job ends.

## How a job travels

1. The API stores the job in PostgreSQL as `QUEUED` and puts its id on the Kafka topic `sandbox.jobs`.
2. A worker takes the id, claims the job (`QUEUED` to `RUNNING`) and runs it in a container.
3. While the job runs, the worker sends its output in small pieces to the topic `sandbox.job-output`. Every API instance reads them and passes them on to the clients watching that job.
4. The worker writes the result and final status to PostgreSQL, where the API reads it, and then puts an `END` message on `sandbox.job-output` so the API closes the job's streams.

A cancel is written to PostgreSQL by the API at once, then sent to every worker on `sandbox.job-control` so the one running the job stops its container.

## Modules

| Module | What it holds |
|---|---|
| `common` | Types shared by the services: job statuses and the Kafka messages |
| `job-store` | The jobs table: its migrations, the `Job` entity and the status-change queries |
| `sandbox` | Runs one job in a Docker container |
| `api-service` | The REST API. Never runs code and never talks to Docker |
| `worker-service` | Takes jobs from Kafka and runs them. Start as many as you need |
