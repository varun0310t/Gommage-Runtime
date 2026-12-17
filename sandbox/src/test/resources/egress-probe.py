# Sends each request on stdin to the session's proxy, as found in HTTPS_PROXY, and prints its
# status code: "CONNECT pypi.org:443" or "GET http://169.254.169.254/". "no answer" means the proxy
# could not be reached at all.
import os
import socket
import sys
from urllib.parse import urlsplit

proxy = urlsplit(os.environ["HTTPS_PROXY"])
for line in sys.stdin.read().splitlines():
    method, target = line.split()
    request = f"{method} {target} HTTP/1.1\r\nHost: {urlsplit(target).netloc or target}\r\n\r\n"
    try:
        with socket.create_connection((proxy.hostname, proxy.port), timeout=10) as connection:
            connection.sendall(request.encode())
            status = connection.recv(4096).decode(errors="replace").split(" ")[1]
    except (OSError, IndexError):
        status = "no answer"
    print(line, status)
