# Runtime image for Python jobs. One container is started from it per job and destroyed afterwards.
#
# Build:  docker build -t sandbox-python images/python
#
# The job's code is mounted read-only at /job and run as main.py. The image holds no job code
# itself, so one build serves every job.
FROM python:3.14-slim

# The root filesystem is read-only at run time, so Python must not try to write .pyc files next
# to the code. Unbuffered output makes each print reach the worker as it happens, which the live
# output stream depends on. HOME points at the only writable place, the tmpfs mounted at /tmp.
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    HOME=/tmp

# Mount point for the job directory.
RUN mkdir /job
WORKDIR /job

# "nobody": an unprivileged user that already exists in the base image. Set here so a container
# is non-root even when the caller forgets --user.
USER 65534:65534

CMD ["python", "/job/main.py"]
