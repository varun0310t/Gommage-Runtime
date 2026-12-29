# Gommage-Runtime
Gommage-Runtime is a distributed runtime that runs untrusted code from AI agents inside isolated, resource-limited Docker containers and streams the output back

## Running it locally

You need Java 25 and Docker. The first build downloads everything else, also the Node.js that builds the website. Each line that starts a service keeps running, so use one terminal per service.

```bash
docker compose up -d                                              # PostgreSQL and Kafka
./gradlew sandboxImages                                           # the Python sandbox image and the session proxy image
./gradlew -q :api-service:bootRun --args='create-key me laptop'   # an account called me, and its first key
./gradlew :api-service:bootRun                                    # API and website on http://localhost:8080
./gradlew :worker-service:bootRun                                 # a worker, which runs the jobs
```

The third line prints a key that starts with `gmg_`. Copy it, because it is shown only this once. Every request needs a key, on your own machine too. The examples below send it as `$AUTH`, which you set once in the terminal you type them in:

```bash
AUTH='Authorization: Bearer gmg_...'
```

To see what has run, open http://localhost:8080 in a browser and sign in with the same key. [Accounts and keys](#accounts-and-keys) is about giving each agent a key of its own, and other people an account of their own.

To run a second worker on the same machine, give it its own name and its own internal port (the first one uses 8081): `GOMMAGE_WORKER_ID=worker-2 GOMMAGE_WORKER_PORT=8082 ./gradlew :worker-service:bootRun`. See [A worker's internal port](#a-workers-internal-port) for workers on other machines.

The API listens on 127.0.0.1 only. To reach it from other machines, give it an address with `GOMMAGE_API_ADDRESS`, such as `0.0.0.0` for every network. Keys then cross that network as plain text, so put [HTTPS](#https) in front unless you trust everyone on it.

### Your own settings

The variables that this page names can go into a file called `.env` in this folder, one on each line. It is the place for passwords and secrets, because git ignores it:

```
GOMMAGE_GITHUB_CLIENT_ID=...
GOMMAGE_GITHUB_CLIENT_SECRET=...
```

- `bootRun` reads it, for the API, for a worker and for commands such as `create-key`. A change counts from the next start.
- A variable that is set in the terminal goes before the file.
- The tests do not read it. A service that is started in another way, such as from an editor, does not either.

### Running the tests

Run the tests with `./gradlew build`. They start their own PostgreSQL and Kafka containers and run real jobs in containers, so Docker must be running. The build also builds the `sandbox-python` image and the `gommage-egress-proxy` image that sessions with network access use, and the tests create the shared `gommage-egress` network if it is missing.

## Running a job

```bash
curl -X POST localhost:8080/api/v1/jobs -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"language": "python", "code": "print(\"hello\")"}'
# {"id":"<job id>","status":"QUEUED"}

curl localhost:8080/api/v1/jobs/<job id> -H "$AUTH"
# {"id":"<job id>","status":"SUCCEEDED","failureReason":null,"exitCode":0,"stdout":"hello\n", ...,"createdBy":"laptop", ...}

curl 'localhost:8080/api/v1/jobs?status=SUCCEEDED' -H "$AUTH"         # all jobs of your account, the newest first
# {"jobs":[{"id":"<job id>","status":"SUCCEEDED","language":"python","createdBy":"laptop", ...}],
#  "page":0,"size":20,"totalJobs":1,"totalPages":1}

curl -X POST localhost:8080/api/v1/jobs/<job id>/cancel -H "$AUTH"    # stops a queued or running job
```

### Watching the output live

```bash
curl -N localhost:8080/api/v1/jobs/<job id>/stream -H "$AUTH"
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
curl localhost:8080/api/v1/sessions/environments -H "$AUTH"
# [{"name":"python","languages":["python","shell"],"network":"OFF","allowedHosts":[]},
#  {"name":"python-pip","languages":["python","shell"],"network":"ALLOWLIST","allowedHosts":["pypi.org","files.pythonhosted.org"]}]

curl -X POST localhost:8080/api/v1/sessions -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"environment": "python", "size": "medium", "limits": {"idleTimeoutSec": 300}}'
# 201 {"id":"<session id>","status":"ACTIVE","environment":"python","network":"OFF","allowedHosts":[],
#      "size":"medium",
#      "limits":{"cpuMillicores":1000,"memoryMb":1024,"workspaceMb":512,"processes":128,
#                "idleTimeoutSec":300,"maxLifetimeSec":3600},
#      "createdBy":"laptop","createdAt":"...","expiresAt":"...","lastUsedAt":"...",
#      "endedAt":null,"endReason":null}

curl -X POST localhost:8080/api/v1/sessions/<session id>/exec -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"language": "python", "code": "x = 42\nopen(\"notes.txt\", \"w\").write(\"hello\\n\")"}'
# {"status":"SUCCEEDED","failureReason":null,"exitCode":0,"stdout":"","stderr":"","outputTruncated":false,"durationMs":72}

curl -X POST localhost:8080/api/v1/sessions/<session id>/exec -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"language": "shell", "code": "cat notes.txt"}'
# {"status":"SUCCEEDED","exitCode":0,"stdout":"hello\n", ...}

curl -X POST localhost:8080/api/v1/sessions/<session id>/exec -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"language": "python", "code": "print(x)"}'
# {"status":"FAILED","failureReason":"NON_ZERO_EXIT","exitCode":1,"stderr":"...NameError: name 'x' is not defined\n", ...}

curl localhost:8080/api/v1/sessions/<session id> -H "$AUTH"              # its status, and why it ended once it has
curl 'localhost:8080/api/v1/sessions?status=ACTIVE' -H "$AUTH"           # all running sessions of your account
curl -X DELETE localhost:8080/api/v1/sessions/<session id> -H "$AUTH"    # 204: ends it and removes its container
```

- An exec answers once it has ended, with the same values as a job: `SUCCEEDED`; `FAILED` with `failureReason` `NON_ZERO_EXIT`, `OOM_KILLED` or `SANDBOX_ERROR`; or `TIMED_OUT`.
- An exec takes `language` (`python` or `shell` in the `python` environment), `code`, and optionally `stdin` and `timeoutSec`.
- Execs to one session run one at a time, in the order they came. An exec sent while another runs waits for its turn. With one running and 4 waiting, the next gets 429.
- A process an exec starts in the background keeps running after the exec has answered, until the session ends.
- A session container has the same restrictions as a job's: a read-only filesystem apart from `/workspace` and `/tmp`, an unprivileged user, limits on memory, CPU, processes and open files, and no network unless its environment gives some (see [Internet access](#internet-access)).

### Sizes

A session is started at a size, which sets its CPU, the memory for its programs, the room for files in `/workspace`, and how many processes and threads it may run. Any environment can run at any size.

| Size | CPU | Memory | `/workspace` | Processes |
|---|---|---|---|---|
| `small`, the default | 0.5 core | 512 MB | 256 MB | 64 |
| `medium` | 1 core | 1024 MB | 512 MB | 128 |
| `large` | 2 cores | 2048 MB | 1024 MB | 256 |

```bash
curl localhost:8080/api/v1/sessions/sizes -H "$AUTH"
# {"defaultSize":"small","sizes":[{"name":"small","cpuMillicores":500,"memoryMb":512,"workspaceMb":256,"processes":64}, ...]}
```

- `size` is optional. An unknown size gets 400 with the sizes there are.
- `/workspace` is held in memory, apart from the programs' memory, so a session's container may use both together: 768 MB for a small one. Files in `/workspace` never take memory from the programs.
- The sizes are set in the API's `application.yaml`, under `gommage.sessions.sizes`, with `gommage.sessions.default-size`. A session keeps the numbers it started with if the sizes change later.
- Each worker takes sessions whose memory and `/workspace` add up to at most `gommage.worker.session-memory-mb` (3072 MB by default: one large session, or four small ones), and at most `gommage.worker.max-sessions` of them (8).
- To run large sessions on Docker Desktop, give Docker more memory under Settings > Resources. Its memory is shared with PostgreSQL, Kafka and the jobs.

### Files in a session

The files in a session's `/workspace` can be listed, downloaded and uploaded without running code. A path is relative to `/workspace`, such as `data/sales.csv`.

```bash
curl -T sales.csv localhost:8080/api/v1/sessions/<session id>/files/data/sales.csv -H "$AUTH"
# 201 {"path":"data/sales.csv","type":"FILE","size":32,"modifiedAt":"..."}

curl localhost:8080/api/v1/sessions/<session id>/files -H "$AUTH"
# {"files":[{"path":"data","type":"FOLDER","size":60,"modifiedAt":"..."},
#           {"path":"data/sales.csv","type":"FILE","size":32,"modifiedAt":"..."}],"truncated":false}

curl -o plot.png localhost:8080/api/v1/sessions/<session id>/files/plot.png -H "$AUTH"
```

- An upload is the raw request body. It creates the file's folders and replaces a file that is already there. It may be at most 1024 MB (`gommage.sessions.max-file-mb`), and has to fit in what is left of the session's `/workspace`, whose size comes from the session's size.
- A download comes as an attachment, with its `Content-Length` and a content type from the file's name.
- The listing has at most 1,000 entries, with `truncated: true` when there were more. `type` is `FILE`, `FOLDER`, `LINK` or `OTHER`.
- In the URL, encode characters such as a space, `?`, `#` and `;` in a path, as `%20`, `%3F`, `%23` and `%3B`.
- A file request does not wait for a running exec, so a file an exec is still writing is read as it is at that moment. Like an exec, a file request keeps the session from going idle.
- Errors: 400 for a path that breaks the rules (absolute, with a `..` in it, or longer than 1,024 characters) or a folder in the way of an upload, 404 for a missing file or a folder, 409 for a session that has ended or is still starting, and 413 for an upload that is too large.
- The files go when the session ends. Download what you need first.

### Internet access

A session has no network unless its environment gives it some. The environment decides, not the request, so an agent cannot widen its own access.

| `network` | What the session's code can reach |
|---|---|
| `OFF`, the default | Nothing: the container has no network at all. |
| `ALLOWLIST` | Only the environment's `allowed-hosts`, on ports 80 and 443. |
| `PUBLIC` | Any public host, on ports 80 and 443. |

The shipped `python-pip` environment can reach PyPI:

```bash
curl -X POST localhost:8080/api/v1/sessions -H "$AUTH" -H 'Content-Type: application/json' -d '{"environment": "python-pip"}'
# 201 {"id":"<session id>","status":"ACTIVE","environment":"python-pip","network":"ALLOWLIST",
#      "allowedHosts":["pypi.org","files.pythonhosted.org"], ...}

curl -X POST localhost:8080/api/v1/sessions/<session id>/exec -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"language": "shell", "code": "pip install --quiet tabulate && python -c \"import tabulate\"", "timeoutSec": 60}'
# {"status":"SUCCEEDED","failureReason":null,"exitCode":0, ...}
```

Each networked session gets a Docker network of its own with no way out: it is internal, and has no gateway, so not even the Docker host has an address on it. On that network the session also gets a [Squid](https://www.squid-cache.org) proxy of its own, its only way out. The proxy refuses every host the session may not reach, and every address in a private, loopback, link-local, CGNAT or reserved range. That covers the Docker host, `host.docker.internal`, cloud metadata at `169.254.169.254`, other sessions and the LAN, on every level. It checks a name against the allowlist before it looks the name up, so code cannot send data out inside DNS lookups of names it makes up.

- What works: whatever uses the `HTTP_PROXY` and `HTTPS_PROXY` variables, which are already set in the session. That includes `pip`, `requests`, `urllib`, `git` over HTTPS, Node's `fetch`, and `curl` in an image that has it.
- What does not: ports other than 80 and 443, `git` over SSH, raw sockets, DNS lookups, and IPv6.
- `pip install` puts packages in `/workspace/.local`. Only pure-Python ones work, because `/workspace` does not run compiled code (it is mounted `noexec`), and a package's commands run as `python -m <module>`. Put packages with compiled parts in the environment's image.
- An environment's hosts are set in the API's `application.yaml`, under `gommage.sessions.environments`. A host is a name such as `pypi.org`, or `*.example.com` for every name under `example.com` and `example.com` itself. An `ALLOWLIST` environment needs at least one host.
- A worker gives sessions network access only if its own settings allow it, and tells the API which levels it gives, so the API places networked sessions only on such workers. With none, creating one gets 503: `No worker can give a python-pip session network access right now`.
- When a session ends, the end of its proxy's access log goes into the worker's log, one line per request, from the logger `io.gommage.sandbox.egress`. A complaint about traffic from your IP address can then be traced to a session:

  ```
  Session <session id> egress: 1797501515.754 10.250.0.1 TCP_DENIED/403 CONNECT example.com:443 -
  ```

What each level does not protect against:

- `ALLOWLIST` does not stop data from being uploaded to an allowed host where anyone can have an account, such as GitHub or a package index. Keep the lists short, and put what you can in the image instead.
- With `PUBLIC`, anything the sandbox can read can leave, and any abuse comes from your IP address. Workers refuse `PUBLIC` sessions unless `allow-public` is on.

The worker's settings, under `gommage.sandbox.egress` in its `application.yaml`:

| Setting | Default | |
|---|---|---|
| `enabled` | `true` | Off (`GOMMAGE_SANDBOX_EGRESS_ENABLED=false`): no session gets network access on this worker. |
| `allow-public` | `false` | Also `PUBLIC` sessions. |
| `subnet-pool` | `10.250.0.0/16` | Where the sessions' networks come from, a `/28` (`subnet-prefix`) each. Must not overlap the LAN or a VPN. |
| `max-connections` | 32 | Connections open at once through one session's proxy. |
| `proxy-memory-mb` | 64 | Each proxy's memory. |
| `deny` | none | Addresses or CIDRs to refuse on top of the private ranges, such as a server's own public IP. |

With `enabled` on, a worker needs:

- A Docker that can make a network with no gateway (`com.docker.network.bridge.gateway_mode_ipv4=isolated`). The worker checks this when it starts, and does not start without it.
- The `gommage-egress-proxy` image, built by `./gradlew sandboxImages`.
- The `gommage-egress` network, the proxies' way out, which the worker creates if it is missing. Every worker on that Docker shares it, and none removes it.

On a Linux server, before you turn it on:

- Add the server's own public IP to `deny`.
- Add a firewall rule as a second wall behind the sealed networks, such as `iptables -I DOCKER-USER -s 10.250.0.0/16 ! -d 10.250.0.0/16 -j DROP`, which drops anything leaving the session networks except to each other's proxies.
- Run `./gradlew :worker-service:test --tests '*EgressContractTests'` there. It starts real sessions and checks every one of these promises from inside them.

### Limits

CPU, memory, `/workspace` and processes come from the session's [size](#sizes). The rest:

| Setting | Default | Maximum |
|---|---|---|
| `limits.idleTimeoutSec`: the session ends when no exec or file request has come for this long | 600 | 600 |
| `limits.maxLifetimeSec`: the session ends this long after it was created, busy or not | 3600 | 3600 |
| An exec's `timeoutSec` | 10 | 60 |
| An exec's `code` | | 64 KiB |
| One uploaded file | | 1024 MB, and what is left of the session's `/workspace` |

### How a session ends

A session goes from `STARTING` to `ACTIVE` to `ENDED`. Once it has ended, `endReason` says why, and an exec or a file request to it gets 409 with the same `endReason` in the body.

| `endReason` | When |
|---|---|
| `CLOSED` | The client deleted it. |
| `IDLE_TIMEOUT` | No exec or file request came for `idleTimeoutSec`. Its worker checks every 30 seconds, so it can take up to that much longer. |
| `MAX_LIFETIME` | `maxLifetimeSec` has passed since it was created. Also checked every 30 seconds. |
| `WORKER_LOST` | Its worker stopped, or has sent no heartbeat for 15 seconds. |
| `START_FAILED` | Its container could not be started. The create answered 503. |
| `CRASHED` | Its container stopped by itself. |

The other errors: 400 for a request that breaks a rule, 401 without a key that works, 404 for an unknown session and for one of another account, 409 for a session that is still starting, 429 for too many waiting execs, and 503 when no worker has room for a session of that size or the session's worker cannot be reached.

### How a session travels

1. Each worker has an internal HTTP port and a row in the `workers` table with its address. It refreshes the row every 5 seconds.
2. On create, the API turns the size into its numbers and picks a worker: of the live ones with a place left and the memory for that size, the one with the most memory left. It stores the session as `STARTING` on it, with the numbers, asks that worker to start the container, and marks the session `ACTIVE`. The worker checks its room again, in case two API instances picked it at once.
3. An exec goes from the API to that worker over HTTP. The worker writes the code to a file and runs it in the container with `docker exec`.
4. A file request goes to the worker the same way. The worker reads and writes the file inside the container with `docker exec`, as the container's unprivileged user, so a path can never reach the worker's own files. An upload is first written to a folder on the worker's machine that the container sees read-only, then copied into `/workspace`. `docker cp` cannot be used: `/workspace` is a `tmpfs`, which it does not see.
5. A session's container runs `sleep` for its lifetime plus a minute and then removes itself, so a worker that dies and never comes back cannot leave a container running for good. A worker that does come back removes its old containers when it starts.

### A worker's internal port

Only the API calls a worker's internal port; clients never do. Each time a worker starts, it makes a new key and stores it in its row of the `workers` table. The API reads it there and sends it with every call, and any call without it gets 401. The port listens on 127.0.0.1:8081 by default (`GOMMAGE_WORKER_ADDRESS`, `GOMMAGE_WORKER_PORT`). A worker on another machine than the API has to listen on its private network address, such as `GOMMAGE_WORKER_ADDRESS=10.0.0.5`, and tell the API where that is with `GOMMAGE_WORKER_URL=http://10.0.0.5:8081`. The key and the code are sent unencrypted, so never make the port reachable from outside a private network.

Update the API and all its workers together. The API of one version and a worker of another may not agree on the tables and the key.

### Known limits

- An exec's output only arrives when the exec has ended. There is no live stream for execs yet.
- If the client's connection drops during an exec, the exec still runs but its result is lost. Execs are not stored.
- A single exec cannot be cancelled. Its time limit, at most 60 seconds, or deleting the session stops it.
- Sessions do not survive a worker restart. They end as `WORKER_LOST`.
- Sessions and jobs share a worker's CPU, with nothing scheduling between them. CPU is not counted when a session is placed: sessions on one worker only get slower when they all work at once.
- A session can only be started at one of the sizes, not with numbers of its own, and keeps its size until it ends.
- A worker's `session-memory-mb` is not checked against the memory Docker really has, and jobs are not counted in it. Keep it under what Docker has, less what the jobs and anything else in Docker need.
- A download cannot be resumed partway (there is no `Range`), and a folder cannot be downloaded in one go.
- A download that fails partway can only be cut short, because its status has already gone out. `curl` then says it got fewer bytes than it was promised.
- The file requests run GNU `find`, `stat`, `cp` and a few other tools in the container, so a session's image has to have them, as Debian-based images such as `python:3.14-slim` do. Alpine's BusyBox tools are not enough.
- A worker that never comes back leaves its jobs' stopped containers and their files on its machine. They use no CPU or memory.
- A worker that is only slow, silent for more than 15 seconds and then back, has its jobs failed and its sessions ended anyway, and the results it sends late are dropped. The API cannot tell a slow worker from a dead one.
- Only silent workers are caught. A job stuck on a worker that is still alive, such as in a Docker call that never returns, stays `RUNNING`.
- The API compares heartbeat times with its own clock, so the clocks of the machines have to agree within a few seconds.

Of network access:

- `ALLOWLIST` trusts everyone who can have an account on an allowed host: data can be uploaded there.
- With `PUBLIC`, a name whose DNS answer changes between the proxy's check and its connection could slip through to an address it refuses, on port 80 or 443: a web page of your router, for example, or a cloud's metadata. Only turn on `PUBLIC` where such an address gives nothing away.
- A networked session's proxy uses up to 64 MB more, which `session-memory-mb` does not count. With 8 networked sessions that is 512 MB.
- There is no bandwidth or request-rate limit, only the cap on connections.
- A connection still open through the proxy when the session ends is not in the worker's log.
- A session's network access is fixed when it starts.
- A networked session takes about half a second longer to start, for its proxy.
- Network access has only been measured on Docker Desktop. A Linux server differs: its gateways are the host itself, and `host.docker.internal` does not exist. Run the contract test there first.
- Jobs (`run_code`) never get network access.

## Using it from an AI agent (MCP)

The API also offers jobs and sessions as tools over [MCP](https://modelcontextprotocol.io), the protocol AI agents such as Claude Code use to find and call tools. The endpoint is `/mcp`, on the API's port. To add it to Claude Code, with a key you made for this agent:

```bash
claude mcp add --transport http gommage http://localhost:8080/mcp --header "Authorization: Bearer gmg_..."
```

Claude Code keeps the key in its own settings, where the model does not see it. Do not add `--scope project`: that writes the key into a file meant to be committed.

The agent then has nine tools:

| Tool | What it does |
|---|---|
| `run_code` | Runs code once in a new sandbox, as `POST /api/v1/jobs` does, and answers when it has ended: `status`, `exitCode`, `stdout` and `stderr`. A run that has not ended after 50 seconds comes back with its `jobId` and its status so far. |
| `get_job` | A job's status, and its result once it has ended. For a run that `run_code` stopped waiting for. |
| `list_jobs` | The account's jobs, the newest first, without their output. `createdBy` says which key submitted each, so an agent finds what another one ran and reads it with `get_job`. |
| `start_session` | Starts a session and answers with its `sessionId`, the languages it runs, what it may reach on the network, its size and limits, and its `filesUrl` and `filesKey`. Every argument is optional: the session is a `small` one in `python` unless the agent asks for another size or environment. |
| `run_in_session` | Runs code in a session's `/workspace`, as an exec does, and answers when it has ended. |
| `end_session` | Ends a session and removes its container. A session that has already ended stays as it is. |
| `list_sessions` | The account's sessions, the newest first, each as `start_session` answers. With it an agent can go on in a session that another one started. |
| `list_files` | Lists the files in a session's `/workspace`, as `GET /api/v1/sessions/{id}/files` does. |
| `get_file` | Shows one file: a PNG, JPEG, GIF or WebP image of up to 1 MB as an image the model can look at, and a UTF-8 text file of up to 64 KB as its text. Any other file comes back as a link to download it from, with a `curl` command. |

```
run_code {"language": "python", "code": "print(2 + 2)"}
→ {"jobId":"<job id>","status":"SUCCEEDED","exitCode":0,"stdout":"4\n","stderr":"","outputTruncated":false,"durationMs":126}
```

- The tools check their arguments with the same rules and limits as the REST API. A mistake comes back as a tool error with the API's message, such as `Unsupported language 'ruby'. Supported: [python]`, so the agent can fix its call and try again. A program that fails is not a tool error: the answer says `FAILED` and why.
- A file's bytes do not go through the model unless it should see them. `filesUrl`, such as `http://localhost:8080/api/v1/sessions/<id>/files`, is where the agent downloads and uploads files from its own shell, with the session's `filesKey`:

  ```bash
  curl -H "Authorization: Bearer <filesKey>" -o plot.png <filesUrl>/plot.png
  curl -H "Authorization: Bearer <filesKey>" -T sales.csv <filesUrl>/data/sales.csv
  ```

  The model has to see this key to write the command. So it opens the files of its one session and nothing else, and once the session has ended it opens nothing.
- When the agent connects, the server tells it what a sandbox is: the folders it can write to, the limits, and how network access works. That text is `spring.ai.mcp.server.instructions` in the API's `application.yaml`, with the numbers filled in from the job and session settings, the list of sizes from `gommage.sessions.sizes`, and one line per environment from `gommage.sessions.environments`, such as `python-pip (python, shell): only pypi.org and files.pythonhosted.org`.
- Every MCP request stands alone, so any API instance can answer it and an API restart loses nothing. A plain JSON-RPC request works without a handshake first:

```bash
curl -X POST localhost:8080/mcp -H "$AUTH" -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc": "2.0", "id": 1, "method": "tools/call",
       "params": {"name": "run_code", "arguments": {"language": "python", "code": "print(2 + 2)"}}}'
```

- A request from a web page gets 403, even with a key. The MCP specification asks servers for this check. A browser names the page in the `Origin` header, and agents send none, so they are not affected. `gommage.mcp.allowed-origins` lets through the origins you list, for a program that passes the header on.

### Limits of the MCP endpoint

- The agent's program has to send the key in a header, as Claude Code does. One that can only sign in with OAuth, such as ChatGPT, cannot connect.
- There is no live output. `run_code` answers once the job has ended, and stops waiting after 50 seconds.
- `run_in_session` answers when the exec has ended, and an exec may first wait for the others in its session. That can take longer than the agent's client waits for a tool call. The exec still runs, but its answer is lost.
- An argument a tool does not have is ignored, such as `timeout` instead of `timeoutSec`.
- A page in a browser cannot call `/mcp`, not even one whose origin is allowed: its browser first asks for permission with a CORS preflight, and the API does not answer those.
- The server speaks MCP version 2025-11-25. The newer 2026-07-28 needs Spring AI 2.1, which needs Spring Boot 4.2.
- There is no upload tool. An agent uploads through `filesUrl` with its own shell, and an agent without one can only write files through code.
- `filesUrl` and the links of `get_file` use the address the agent called `/mcp` on. Behind a proxy they point to the wrong place, unless the API is told to believe it, see [HTTPS](#https).

## Accounts and keys

Every job and session belongs to an account, and so does every key. All keys of one account see the same work, so your agents see what the others did, and so do you. Another account sees none of it.

| Who asks for one of your jobs or sessions | Answer |
|---|---|
| You, or one of your agents | The job or session. `createdBy` is the name of the key that started it. |
| Someone with a key of another account | 404, as if there were none |
| Someone without a key, or with a revoked one | 401 |

Give each agent a key of its own. Then you see which one did what, and can revoke one key without stopping the others.

The same program runs in two ways, which differ only in who gets an account:

| | For people you choose, the default | For everyone |
|---|---|---|
| Who gets an account | Those you make a key for with a command, and those whose GitHub names you list | Whoever signs in with GitHub |
| A GitHub app | Only if you list GitHub names | Needed |
| HTTPS | Needed, unless you trust everyone on the network | Needed |

### For people you choose

These commands run on the server's machine:

```bash
./gradlew -q :api-service:bootRun --args='create-key me claude-code'   # another key for your account
./gradlew -q :api-service:bootRun --args='create-key friend laptop'    # a new account, and its first key
./gradlew -q :api-service:bootRun --args='revoke-key me claude-code'   # its next request gets 401
./gradlew -q :api-service:bootRun --args='list-keys'                   # the names of all keys, of every account
```

- They need only the database, so they work whether the API is running or not.
- Only a hash of each key is stored. A lost key cannot be shown again: revoke it and make another.
- An account uses a key's name only once, also after the key is revoked. So `createdBy` always means one key.
- Jobs and sessions from before there were accounts belong to an account called `legacy`. Make a key for it to see them.

### The website

The website is on the API's port. It shows an account's sessions and jobs, which key started each, and a job's code and output, and keeps the lists up to date while you look. It cannot start anything.

People sign in with an API key, or with GitHub if that is set up. A key only shows the work. Someone who came from GitHub can also make and revoke the account's keys, so a leaked key cannot be used to make more.

The website and the API have separate doors. A sign-in opens only the website, and the API and `/mcp` take only keys, so another site that is open in your browser cannot run code with your sign-in. A sign-in ends when you sign out, after 12 hours without a visit, when the API restarts, or when the key it was made with is revoked.

### Signing in with GitHub

A person's first sign-in with GitHub makes their account, named as they are on GitHub. To set it up:

1. On GitHub, go to Settings > Developer settings > OAuth apps and register a new one. The homepage URL is your server's address, such as `http://localhost:8080`. The authorization callback URL is that address followed by `/login/oauth2/code/github`.
2. Generate a client secret there, put these variables into [`.env`](#your-own-settings), and start the API.

| Variable | Default | |
|---|---|---|
| `GOMMAGE_GITHUB_CLIENT_ID`, `GOMMAGE_GITHUB_CLIENT_SECRET` | none | The id and secret of that app. Without them the website takes only keys. |
| `GOMMAGE_SIGN_UP_GITHUB_NAMES` | none | Who may sign in, by their GitHub names, such as `octocat,hubot`. |
| `GOMMAGE_SIGN_UP_OPEN` | `false` | `true` lets in everyone on GitHub. Read [For everyone](#for-everyone) first. |

- Open the website at the address you registered. If that is `localhost`, then `127.0.0.1` does not work.
- Gommage only asks GitHub who someone is, and for no permission. It stores their GitHub number and name. The number finds their account again, also after they change their name.
- A first sign-in never leads into an account made with a command, even one of the same name, because that name may be someone else's on GitHub. The new account is then called `octocat-2`. To use one account for both, sign in with GitHub first, and use the name of that account in `create-key`.
- Someone you take off the list cannot sign in any more, but their keys go on working until you revoke them.
- When someone on the list changes their name on GitHub, change the list too. Someone else can take the old name.

### For everyone

With `GOMMAGE_SIGN_UP_OPEN=true`, anyone on GitHub gets an account and can run code on your workers. The sign-in is only one part of a public service. Leave this off until you also have:

- **Limits for each account.** There are none, so one account can take every place on the workers. It can also fill the database, because a job's `stdin` may have any size.
- **A way to block an account.** You can revoke its keys, but its owner can make new ones.
- **A stronger wall around the code.** Containers share the machine's kernel, so one bug in it could let a stranger out. gVisor and small virtual machines are the usual answers.
- **Checks on new people**, such as asking for a card. Free computers attract people who mine cryptocurrency.
- **HTTPS, and real passwords.** The PostgreSQL in `docker-compose.yml` has a password that everyone can read here, and Kafka has none.

### HTTPS

The API itself speaks only HTTP. Put a proxy that does HTTPS on the same machine, such as [Caddy](https://caddyserver.com) with this `Caddyfile`:

```
gommage.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

Then start the API with `SERVER_FORWARDHEADERSSTRATEGY=native` in its [settings](#your-own-settings), so that it believes the proxy about its address. Without it, GitHub is asked to send people back to an `http://` address, and agents get such links to their files.

The API takes the address from the headers `X-Forwarded-Proto` and `X-Forwarded-Host`, which Caddy sends by itself, and only from a proxy with a private address. A proxy on another port than 443 also has to send `X-Forwarded-Port`.

### Limits of accounts and keys

- Every key of an account can do everything in it, such as end a session another agent is using. An agent that should be kept apart needs an account of its own.
- Keys do not expire, and none is only for reading.
- A revoked key stops at its next request. A live stream that is already open goes on until the job ends, or for 30 minutes at most.
- The API keeps the website's sign-ins in memory. With several API instances, a browser has to reach the same one each time.

## Modules

| Module | What it holds |
|---|---|
| `common` | Types shared by the services: job and session statuses, the Kafka messages and the worker's session requests |
| `job-store` | The tables, of jobs, sessions, workers, accounts, keys and people: their migrations, entities and status-change queries |
| `sandbox` | Runs one job, or a session's execs, in Docker containers |
| `api-service` | The REST API, the MCP endpoint for agents and the website for people. Knows whose key is whose. Places sessions on workers and passes their execs on. Never runs code and never talks to Docker |
| `worker-service` | Takes jobs from Kafka and runs them, and holds sessions on its internal port. Start as many as you need |
| `website` | The website's pages, in React and TypeScript. The API serves them |

## Changing the website

The pages are in `website/src`, and [main.tsx](website/src/main.tsx) lists them. While the API is running, this command shows them on http://localhost:5173, with each change as soon as you save it:

```bash
./gradlew :website:dev
```

- Sign in there with a key. To use GitHub, sign in on http://localhost:8080 first. Your browser uses that sign-in on both.
- The API has the pages in its own jar, so there a change shows after the next start.
- You need no Node.js of your own. To add a package, use the one that Gradle downloaded: `cd website && PATH="$PWD/build/node/bin:$PATH" npm install <package>`.
- The pages ask the API for what they show, under `/website/`. Those addresses are only for the pages and may change at any time. Programs use the REST API.
