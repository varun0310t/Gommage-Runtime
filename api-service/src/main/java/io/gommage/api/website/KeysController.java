package io.gommage.api.website;

import io.gommage.api.auth.ApiKeyException;
import io.gommage.api.auth.ApiKeys;
import io.gommage.jobstore.ApiKey;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Only for a person who signed in with GitHub, see {@link WebsiteConfiguration}. */
@RestController
@RequestMapping("/website/keys")
class KeysController {

    private final ApiKeys keys;

    KeysController(ApiKeys keys) {
        this.keys = keys;
    }

    /** @param revokedAt null while the key works */
    record KeyRow(String name, Instant createdAt, Instant revokedAt) {

        static KeyRow of(ApiKey key) {
            return new KeyRow(key.getName(), key.getCreatedAt(), key.getRevokedAt());
        }
    }

    record NewKeyRequest(@NotNull String name) {
    }

    /** @param key only here. Nobody can read it again after this */
    record NewKey(String name, String key) {
    }

    @GetMapping
    List<KeyRow> list() {
        return keys.list(Visitor.current().accountId()).stream().map(KeyRow::of).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    NewKey create(@Valid @RequestBody NewKeyRequest request) {
        String name = request.name().strip();
        return new NewKey(name, keys.create(Visitor.current().accountId(), name));
    }

    /** 204, also for a key that was revoked before. */
    @PostMapping("/{name}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@PathVariable String name) {
        keys.revoke(Visitor.current().accountId(), name);
    }

    @ExceptionHandler(ApiKeyException.class)
    ProblemDetail nameNotPossible(ApiKeyException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
