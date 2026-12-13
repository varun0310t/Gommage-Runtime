package io.gommage.api.error;

import io.gommage.api.job.InvalidJobException;
import io.gommage.api.job.JobAlreadyFinishedException;
import io.gommage.api.job.JobNotFoundException;
import io.gommage.api.messaging.QueueUnavailableException;
import io.gommage.api.session.InvalidSessionException;
import io.gommage.api.session.NoWorkerAvailableException;
import io.gommage.api.session.SessionBusyException;
import io.gommage.api.session.SessionEndedException;
import io.gommage.api.session.SessionFileNotFoundException;
import io.gommage.api.session.SessionNotFoundException;
import io.gommage.api.session.SessionStartingException;
import io.gommage.api.session.UploadTooLargeException;
import io.gommage.common.session.InvalidWorkspacePathException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns exceptions into RFC 9457 problem responses (application/problem+json). The base class
 * covers Spring's own errors, such as malformed JSON or a path id that is not a UUID.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(JobNotFoundException.class)
    ProblemDetail jobNotFound(JobNotFoundException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(JobAlreadyFinishedException.class)
    ProblemDetail jobAlreadyFinished(JobAlreadyFinishedException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    /** The cause names brokers and internals, so the client gets a plain message only. */
    @ExceptionHandler(QueueUnavailableException.class)
    ProblemDetail queueUnavailable(QueueUnavailableException ex) {
        logger.error("The job queue is unavailable", ex);
        return ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, "The job queue is unavailable. Try again shortly.");
    }

    @ExceptionHandler(InvalidJobException.class)
    ProblemDetail invalidJob(InvalidJobException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(InvalidSessionException.class)
    ProblemDetail invalidSession(InvalidSessionException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(SessionNotFoundException.class)
    ProblemDetail sessionNotFound(SessionNotFoundException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /** Names the reason as "endReason", such as IDLE_TIMEOUT or WORKER_LOST. */
    @ExceptionHandler(SessionEndedException.class)
    ProblemDetail sessionEnded(SessionEndedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        if (ex.reason() != null) {
            problem.setProperty("endReason", ex.reason().name());
        }
        return problem;
    }

    @ExceptionHandler(SessionStartingException.class)
    ProblemDetail sessionStarting(SessionStartingException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(SessionBusyException.class)
    ProblemDetail sessionBusy(SessionBusyException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
    }

    /** The message is a plain one. The cause, which names hosts and ports, has been logged. */
    @ExceptionHandler(NoWorkerAvailableException.class)
    ProblemDetail noWorkerAvailable(NoWorkerAvailableException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }

    @ExceptionHandler(InvalidWorkspacePathException.class)
    ProblemDetail invalidWorkspacePath(InvalidWorkspacePathException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(SessionFileNotFoundException.class)
    ProblemDetail sessionFileNotFound(SessionFileNotFoundException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(UploadTooLargeException.class)
    ProblemDetail uploadTooLarge(UploadTooLargeException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, ex.getMessage());
    }

    /** Adds an "errors" object, field name to message, so the client can see which field is wrong. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.putIfAbsent(error.getField(), error.getDefaultMessage());
        }
        ProblemDetail body = ex.getBody();
        body.setProperty("errors", errors);
        return handleExceptionInternal(ex, body, headers, status, request);
    }
}
