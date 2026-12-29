package io.gommage.api.website;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What the pages ask first: who is looking at them. */
@RestController
class VisitorController {

    private final SignUpProperties signUp;

    VisitorController(SignUpProperties signUp) {
        this.signUp = signUp;
    }

    /**
     * @param visitor null when nobody is signed in
     * @param gitHub whether people can sign in with it, or only with a key
     */
    record WhoIsLooking(SignedIn visitor, boolean gitHub) {
    }

    /** @param keyName the API key they signed in with. Null for a person who came from GitHub */
    record SignedIn(String accountName, String keyName, boolean managesKeys) {

        static SignedIn of(Visitor visitor) {
            return new SignedIn(visitor.accountName(), visitor.keyName(), visitor.managesKeys());
        }
    }

    @GetMapping("/website/visitor")
    WhoIsLooking whoIsLooking() {
        return new WhoIsLooking(
                Visitor.signedIn().map(SignedIn::of).orElse(null), signUp.github().isSetUp());
    }
}
