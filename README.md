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

A job goes from `QUEUED` to `RUNNING` to one of `SUCCEEDED`, `FAILED` or `TIMED_OUT`, or to `CANCELLED` if it is cancelled before it finishes. Each job runs in its own container with no network, a read-only filesystem, an unprivileged user, and limits on memory, CPU, processes and time. The container is removed when the job ends.

## How a job travels

1. The API stores the job in PostgreSQL as `QUEUED` and puts its id on the Kafka topic `sandbox.jobs`.
2. A worker takes the id, claims the job (`QUEUED` to `RUNNING`) and runs it in a container.
3. The worker writes the result and final status to PostgreSQL, where the API reads it.

A cancel is written to PostgreSQL by the API at once, then sent to every worker on `sandbox.job-control` so the one running the job stops its container.

## Modules

| Module | What it holds |
|---|---|
| `common` | Types shared by the services: job statuses and the Kafka messages |
| `job-store` | The jobs table: its migrations, the `Job` entity and the status-change queries |
| `sandbox` | Runs one job in a Docker container |
| `api-service` | The REST API. Never runs code and never talks to Docker |
| `worker-service` | Takes jobs from Kafka and runs them. Start as many as you need |
