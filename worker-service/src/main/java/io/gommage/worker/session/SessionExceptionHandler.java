package io.gommage.worker.session;

import io.gommage.common.session.InvalidWorkspacePathException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.util.DisconnectedClientHelper;

/** The base class covers Spring's own errors, such as malformed JSON or an id that is not a UUID. */
@RestControllerAdvice
class SessionExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(InvalidSessionRequestException.class)
    ProblemDetail invalid(InvalidSessionRequestException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(NotHeldHereException.class)
    ProblemDetail notHeldHere(NotHeldHereException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(AlreadyStartedException.class)
    ProblemDetail alreadyStarted(AlreadyStartedException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    /** Names the reason as "endReason", so the API can pass it on. */
    @ExceptionHandler(SessionEndedException.class)
    ProblemDetail ended(SessionEndedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        if (ex.reason() != null) {
            problem.setProperty("endReason", ex.reason().name());
        }
        return problem;
    }

    @ExceptionHandler(SessionBusyException.class)
    ProblemDetail busy(SessionBusyException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
    }

    @ExceptionHandler(NoRoomException.class)
    ProblemDetail noRoom(NoRoomException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }

    @ExceptionHandler(NetworkUnavailableException.class)
    ProblemDetail networkUnavailable(NetworkUnavailableException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }

    /** The cause can name host paths and Docker internals, so it goes to the log only. */
    @ExceptionHandler(StartFailedException.class)
    ProblemDetail startFailed(StartFailedException ex) {
        logger.error(ex.getMessage(), ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
    }

    @ExceptionHandler(InvalidWorkspacePathException.class)
    ProblemDetail invalidPath(InvalidWorkspacePathException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    /**
     * Names the path as "path". The API reads a 404 without it as this worker not holding the
     * session, and ends the session as WORKER_LOST.
     */
    @ExceptionHandler(MissingFileException.class)
    ProblemDetail missingFile(MissingFileException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setProperty("path", ex.path());
        return problem;
    }

    @ExceptionHandler(UploadTooLargeException.class)
    ProblemDetail tooLarge(UploadTooLargeException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, ex.getMessage());
    }

    /** The cause can name host paths and Docker internals, so it goes to the log only. */
    @ExceptionHandler(FilesFailedException.class)
    ProblemDetail filesFailed(FilesFailedException ex) {
        if (DisconnectedClientHelper.isClientDisconnectedException(ex)) {
            // The API stopped sending an upload, as it does once one passes its size limit, and has
            // already answered its own client.
            logger.debug(ex.getMessage(), ex);
        } else {
            logger.error(ex.getMessage(), ex);
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
    }
}
