# Gommage-Runtime
Gommage-Runtime is a distributed runtime that runs untrusted code from AI agents inside isolated, resource-limited Docker containers and streams the output back

## Running it locally

You need Java 25 and Docker.

```bash
docker compose up -d                              # PostgreSQL
docker build -t sandbox-python images/python      # runtime image for Python jobs
./gradlew :api-service:bootRun                    # API on http://localhost:8080
```

Run the tests with `./gradlew build`. They start their own PostgreSQL container, so Docker must be running.
