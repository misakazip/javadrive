package javadrive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class AuthTest {
    @Test
    void challengeMatchesRfc7636TestVector() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                Auth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
    }

    @Test
    void extractsCodeFromPastedUrl() {
        // Google's codes contain '/', so they arrive percent-encoded inside the URL.
        assertEquals("4/0Ab_c-d", Auth.extractCode("http://127.0.0.1:1234/?state=s1&code=4%2F0Ab_c-d&scope=x", "s1"));
        assertEquals("4/0Ab_c-d", Auth.extractCode("4/0Ab_c-d", "s1"), "pasting just the code works too");
    }

    @Test
    void rejectsForeignStateAndDeniedConsent() {
        assertThrows(CliException.class, () -> Auth.extractCode("http://127.0.0.1:1234/?state=other&code=x", "s1"));
        assertThrows(CliException.class, () -> Auth.extractCode("http://127.0.0.1:1234/?state=s1&error=access_denied", "s1"));
    }
}
