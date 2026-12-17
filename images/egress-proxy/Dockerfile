# The proxy each networked session reaches the internet through. The worker writes the session's
# squid.conf into a folder of its own and mounts it read-only at /etc/gommage.
#
# Build:  docker build -t gommage-egress-proxy images/egress-proxy
FROM alpine:3.22

RUN apk add --no-cache squid

# Squid's own unprivileged user. Started as that user, Squid never runs as root at all.
USER squid

# -N: stay in the foreground as the container's main process.
CMD ["squid", "-N", "-f", "/etc/gommage/squid.conf"]
