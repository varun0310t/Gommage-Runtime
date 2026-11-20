package io.gommage.common.session;

/**
 * One command to run in a session.
 *
 * @param language which exec kind of the session's environment runs the code, such as "python"
 *     or "shell"
 * @param code the code to run. It is saved as a file and run in the session's /workspace folder.
 * @param stdin text the code can read from standard input. Null means none.
 * @param timeoutSec after this many seconds the code is killed. At least 1.
 */
public record ExecRequest(String language, String code, String stdin, int timeoutSec) {
}
