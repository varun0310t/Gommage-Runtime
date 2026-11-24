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

To run a second worker on the same machine, give it its own name and its own internal port (the first one uses 8081): `GOMMAGE_WORKER_ID=worker-2 GOMMAGE_WORKER_PORT=8082 ./gradlew :worker-service:bootRun`. See [A worker's internal port](#a-workers-internal-port) for workers on other machines.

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

If a worker stops while it runs a job, the job ends as `FAILED` with `failureReason` `WORKER_LOST`, and clients watching it get `done`. The job is not run again; submit it again to retry it.

- Every worker refreshes its row in the `workers` table every 5 seconds. Every 10 seconds the API fails the running jobs of the workers that have not refreshed theirs for 15 seconds, so a job fails within about 25 seconds of its worker's last heartbeat.
- A worker that starts again before then fails the jobs it was running itself.
- The worker stops a job at its time limit. Its container also stops by itself 10 seconds later, so a job cannot run on for good when its worker is gone. A worker that starts again removes the containers and files its jobs left behind.

## Sessions

A job runs one piece of code in a new container that is removed afterwards. A session is a container that stays alive between commands, so an agent can work in steps: write a file, run it, look at the result, change it and run it again. Use a job for a single run, and a session when later code needs what earlier code left behind.

Only files carry over. Each exec is a new process that starts in `/workspace`: the files it writes there are there for the next exec, but its variables are gone when it ends.

```bash
curl -X POST localhost:8080/api/v1/sessions -H 'Content-Type: application/json' \
  -d '{"environment": "python", "limits": {"idleTimeoutSec": 300}}'
# 201 {"id":"<session id>","status":"ACTIVE","environment":"python",
#      "limits":{"cpuMillicores":500,"memoryMb":512,"idleTimeoutSec":300,"maxLifetimeSec":3600},
#      "createdAt":"...","expiresAt":"...","lastUsedAt":"...","endedAt":null,"endReason":null}

curl -X POST localhost:8080/api/v1/sessions/<session id>/exec -H 'Content-Type: application/json' \
  -d '{"language": "python", "code": "x = 42\nopen(\"notes.txt\", \"w\").write(\"hello\\n\")"}'
# {"status":"SUCCEEDED","failureReason":null,"exitCode":0,"stdout":"","stderr":"","outputTruncated":false,"durationMs":72}

curl -X POST localhost:8080/api/v1/sessions/<session id>/exec -H 'Content-Type: application/json' \
  -d '{"language": "shell", "code": "cat notes.txt"}'
# {"status":"SUCCEEDED","exitCode":0,"stdout":"hello\n", ...}

curl -X POST localhost:8080/api/v1/sessions/<session id>/exec -H 'Content-Type: application/json' \
  -d '{"language": "python", "code": "print(x)"}'
# {"status":"FAILED","failureReason":"NON_ZERO_EXIT","exitCode":1,"stderr":"...NameError: name 'x' is not defined\n", ...}

curl localhost:8080/api/v1/sessions/<session id>              # its status, and why it ended once it has
curl -X DELETE localhost:8080/api/v1/sessions/<session id>    # 204: ends it and removes its container
```

- An exec answers once it has ended, with the same values as a job: `SUCCEEDED`; `FAILED` with `failureReason` `NON_ZERO_EXIT`, `OOM_KILLED` or `SANDBOX_ERROR`; or `TIMED_OUT`.
- An exec takes `language` (`python` or `shell` in the `python` environment), `code`, and optionally `stdin` and `timeoutSec`.
- Execs to one session run one at a time, in the order they came. An exec sent while another runs waits for its turn. With one running and 4 waiting, the next gets 429.
- A process an exec starts in the background keeps running after the exec has answered, until the session ends.
- A session container has the same restrictions as a job's: no network, a read-only filesystem apart from `/workspace` and `/tmp`, an unprivileged user, and limits on memory, CPU, processes and open files.

### Limits

| Setting | Default | Maximum |
|---|---|---|
| `limits.cpuMillicores` | 500 | 2000 |
| `limits.memoryMb`, which also holds the files in `/workspace` (at most 64 MB of them) | 512 | 1024 |
| `limits.idleTimeoutSec`: the session ends when no exec has run for this long | 600 | 600 |
| `limits.maxLifetimeSec`: the session ends this long after it was created, busy or not | 3600 | 3600 |
| An exec's `timeoutSec` | 10 | 60 |
| An exec's `code` | | 64 KiB |

### How a session ends

A session goes from `STARTING` to `ACTIVE` to `ENDED`. Once it has ended, `endReason` says why, and an exec to it gets 409 with the same `endReason` in the body.

| `endReason` | When |
|---|---|
| `CLOSED` | The client deleted it. |
| `IDLE_TIMEOUT` | No exec ran for `idleTimeoutSec`. Its worker checks every 30 seconds, so it can take up to that much longer. |
| `MAX_LIFETIME` | `maxLifetimeSec` has passed since it was created. Also checked every 30 seconds. |
| `WORKER_LOST` | Its worker stopped, or has sent no heartbeat for 15 seconds. |
| `START_FAILED` | Its container could not be started. The create answered 503. |
| `CRASHED` | Its container stopped by itself. |

The other errors: 400 for a request that breaks a rule, 404 for an unknown session, 409 for a session that is still starting, 429 for too many waiting execs, and 503 when no worker has room for a new session or the session's worker cannot be reached.

### How a session travels

1. Each worker has an internal HTTP port and a row in the `workers` table with its address. It refreshes the row every 5 seconds.
2. On create, the API picks the live worker with the fewest sessions that has room for one more (8 per worker by default), stores the session as `STARTING` on it, asks that worker to start the container, and marks the session `ACTIVE`.
3. An exec goes from the API to that worker over HTTP. The worker writes the code to a file and runs it in the container with `docker exec`.
4. A session's container runs `sleep` for its lifetime plus a minute and then removes itself, so a worker that dies and never comes back cannot leave a container running for good. A worker that does come back removes its old containers when it starts.

### A worker's internal port

Only the API calls a worker's internal port; clients never do. The port has no authentication: anyone who can reach it can start sessions and run code in them. It listens on 127.0.0.1:8081 by default (`GOMMAGE_WORKER_ADDRESS`, `GOMMAGE_WORKER_PORT`). A worker on another machine than the API has to listen on its private network address, such as `GOMMAGE_WORKER_ADDRESS=10.0.0.5`, and tell the API where that is with `GOMMAGE_WORKER_URL=http://10.0.0.5:8081`. Never make the port reachable from outside a private network.

### Known limits

- An exec's output only arrives when the exec has ended. There is no live stream for execs yet.
- If the client's connection drops during an exec, the exec still runs but its result is lost. Execs are not stored.
- A single exec cannot be cancelled. Its time limit, at most 60 seconds, or deleting the session stops it.
- Sessions do not survive a worker restart. They end as `WORKER_LOST`.
- Sessions and jobs share a worker's CPU, with nothing scheduling between them.
- There are no endpoints to upload or download files. Files are written and read through execs.
- A worker that never comes back leaves its jobs' stopped containers and their files on its machine. They use no CPU or memory.
- A worker that is only slow, silent for more than 15 seconds and then back, has its jobs failed and its sessions ended anyway, and the results it sends late are dropped. The API cannot tell a slow worker from a dead one.
- Only silent workers are caught. A job stuck on a worker that is still alive, such as in a Docker call that never returns, stays `RUNNING`.
- The API compares heartbeat times with its own clock, so the clocks of the machines have to agree within a few seconds.

## Using it from an AI agent (MCP)

The API also offers jobs and sessions as tools over [MCP](https://modelcontextprotocol.io), the protocol AI agents such as Claude Code use to find and call tools. The endpoint is `/mcp`, on the API's port. To add it to Claude Code:

```bash
claude mcp add --transport http gommage http://localhost:8080/mcp
```

The agent then has five tools:

| Tool | What it does |
|---|---|
| `run_code` | Runs code once in a new sandbox, as `POST /api/v1/jobs` does, and answers when it has ended: `status`, `exitCode`, `stdout` and `stderr`. A run that has not ended after 50 seconds comes back with its `jobId` and its status so far. |
| `get_job` | A job's status, and its result once it has ended. For a run that `run_code` stopped waiting for. |
| `start_session` | Starts a session and answers with its `sessionId`, the languages it runs and its limits. Every argument is optional: the environment is `python` unless the agent asks for another. |
| `run_in_session` | Runs code in a session's `/workspace`, as an exec does, and answers when it has ended. |
| `end_session` | Ends a session and removes its container. A session that has already ended stays as it is. |

```
run_code {"language": "python", "code": "print(2 + 2)"}
→ {"jobId":"<job id>","status":"SUCCEEDED","exitCode":0,"stdout":"4\n","stderr":"","outputTruncated":false,"durationMs":126}
```

- The tools check their arguments with the same rules and limits as the REST API. A mistake comes back as a tool error with the API's message, such as `Unsupported language 'ruby'. Supported: [python]`, so the agent can fix its call and try again. A program that fails is not a tool error: the answer says `FAILED` and why.
- When the agent connects, the server tells it what a sandbox is: no network, the folders it can write to, and the limits. That text is `spring.ai.mcp.server.instructions` in the API's `application.yaml`, with the numbers filled in from the job and session settings.
- Every MCP request stands alone, so any API instance can answer it and an API restart loses nothing. A plain JSON-RPC request works without a handshake first:

```bash
curl -X POST localhost:8080/mcp -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc": "2.0", "id": 1, "method": "tools/call",
       "params": {"name": "run_code", "arguments": {"language": "python", "code": "print(2 + 2)"}}}'
```

- A request from a web page gets 403, unless the page's origin is in `gommage.mcp.allowed-origins`, which is empty by default. A browser names the page in the `Origin` header, and without this check a page open in your browser could run code through a Gommage on localhost. Agents send no `Origin`, so they are not affected. To call `/mcp` from a page in a browser, add the page's origin, such as `http://localhost:6274` for the MCP Inspector's page.

### Limits of the MCP endpoint

- There is no authentication, as with the REST API: anyone who can reach port 8080 can run code through `/mcp`.
- There is no live output. `run_code` answers once the job has ended, and stops waiting after 50 seconds.
- `run_in_session` answers when the exec has ended, and an exec may first wait for the others in its session. That can take longer than the agent's client waits for a tool call. The exec still runs, but its answer is lost.
- An argument a tool does not have is ignored, such as `timeout` instead of `timeoutSec`.
- The server speaks MCP version 2025-11-25. The newer 2026-07-28 needs Spring AI 2.1, which needs Spring Boot 4.2.
- The `Origin` check only stops web pages, not other programs. It is not authentication.
- There are no tools for files. Files are written and read through code, as with the REST API.

## Modules

| Module | What it holds |
|---|---|
| `common` | Types shared by the services: job and session statuses, the Kafka messages and the worker's session requests |
| `job-store` | The jobs, sessions and workers tables: their migrations, entities and status-change queries |
| `sandbox` | Runs one job, or a session's execs, in Docker containers |
| `api-service` | The REST API, and the MCP endpoint for agents. Places sessions on workers and passes their execs on. Never runs code and never talks to Docker |
| `worker-service` | Takes jobs from Kafka and runs them, and holds sessions on its internal port. Start as many as you need |
