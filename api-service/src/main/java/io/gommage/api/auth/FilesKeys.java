package io.gommage.api.auth;

import io.gommage.jobstore.SessionRepository;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The key to the files of one session. An agent's model gets it, to move files with curl: the
 * agent's API key is in its program's settings, where the model cannot see it.
 */
@Component
public class FilesKeys {

    private final SessionRepository sessions;

    FilesKeys(SessionRepository sessions) {
        this.sessions = sessions;
    }

    public static String newKey() {
        return KeyFormat.FILES_KEY.newKey();
    }

    /**
     * Empty for a key that no session has. The key of a session that has ended still counts, so its
     * holder is told that the session has ended, and why.
     */
    Optional<Caller> callerOf(String key) {
        if (!KeyFormat.FILES_KEY.looksRight(key)) {
            return Optional.empty();
        }
        return sessions.findByFilesKey(key)
                .map(session -> new Caller(
                        session.getAccountId(), session.getCreatedBy(), Caller.filesOf(session.getId().toString())));
    }
}
