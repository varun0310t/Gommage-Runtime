# For Python jobs and sessions. It holds no code, so one build serves them all.
#
# Build:  docker build -t sandbox-python images/python
#
# Debian-based, so it has the GNU find, stat and cp that a session's file requests need.
FROM python:3.14-slim

# The root filesystem is read-only at run time, so Python must not try to write .pyc files next
# to the code. Unbuffered output makes each print reach the worker as it happens, which the live
# output stream depends on. HOME points at the only writable place, the tmpfs mounted at /tmp.
# In a session with network access, pip install puts packages in /workspace, which is far larger
# than /tmp, and keeps no cache. /workspace does not run programs, so a package's commands run as
# python -m <module>, and pip need not warn that its scripts folder is not on PATH. A job has no
# /workspace and no network, so it is unaffected.
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    HOME=/tmp \
    PYTHONUSERBASE=/workspace/.local \
    PIP_NO_CACHE_DIR=1 \
    PIP_NO_WARN_SCRIPT_LOCATION=1

# A job's code is mounted here, read-only.
RUN mkdir /job
WORKDIR /job

# "nobody": an unprivileged user that already exists in the base image. Set here so a container
# is non-root even when the caller forgets --user.
USER 65534:65534

CMD ["python", "/job/main.py"]
