package io.gommage.api.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers a request that was not let in. The endpoints' own errors go through ApiExceptionHandler,
 * which such a request never reaches.
 */
@Component
class AuthProblems implements AuthenticationEntryPoint, AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(AuthProblems.class);

    private final JsonMapper json;

    AuthProblems(JsonMapper json) {
        this.json = json;
    }

    /** A missing, a wrong and a revoked key get the same answer, so it gives nothing away about any key. */
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
            throws IOException {
        if (e instanceof AuthenticationServiceException) {
            // Not 401: the key may well be fine, and its owner would think it is not.
            log.error("An API key could not be checked", e);
            send(response, HttpStatus.SERVICE_UNAVAILABLE, "Your key could not be checked. Try again shortly.");
            return;
        }
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        send(response, HttpStatus.UNAUTHORIZED,
                "This API needs a key that works, in the header 'Authorization: Bearer <key>'.");
    }

    /** Only for a files key, since an API key opens everything. */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
            throws IOException {
        send(response, HttpStatus.FORBIDDEN, "This key opens only the files of the session it was made for.");
    }

    private void send(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), ProblemDetail.forStatusAndDetail(status, detail));
    }
}
