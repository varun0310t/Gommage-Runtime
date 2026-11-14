# Gommage-Runtime
Gommage-Runtime is a distributed runtime that runs untrusted code from AI agents inside isolated, resource-limited Docker containers and streams the output back

## Running it locally

You need Java 25 and Docker.

```bash
docker compose up -d                              # PostgreSQL
docker build -t sandbox-python images/python      # runtime image for Python jobs
./gradlew :api-service:bootRun                    # API on http://localhost:8080
```

Run the tests with `./gradlew build`. They start their own PostgreSQL container and run real jobs in containers, so Docker must be running. The build also builds the `sandbox-python` image.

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

## Modules

| Module | What it holds |
|---|---|
| `common` | Types shared by the services, such as the job statuses |
| `sandbox` | Runs one job in a Docker container |
| `api-service` | The REST API. For now it also runs the jobs, on background threads |
| `worker-service` | Empty for now. It takes over running jobs once the queue exists |
