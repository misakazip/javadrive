package javadrive;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleTokenResponse;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.google.api.services.drive.DriveScopes;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Authentication with Google's OAuth 2.0 flow for desktop apps.
 *
 * <p>After login, Google redirects the browser to {@code http://127.0.0.1:port}.
 * The result is accepted in two ways:
 *
 * <ul>
 *   <li>Login in a browser on this machine: the redirect reaches a temporary HTTP server started here,
 *       and authentication completes on its own.</li>
 *   <li>Login in a browser on another machine (e.g. when running over SSH): the redirect cannot reach
 *       us, so the user pastes the URL left in the browser's address bar into the terminal.</li>
 * </ul>
 */
final class Auth {
    static final JsonFactory JSON = GsonFactory.getDefaultInstance();

    /** Key under which the token is stored. Only one account is handled, so a constant is enough. */
    private static final String USER = "user";

    private Auth() {}

    /** Prints the login URL, waits for authentication to complete, and stores the resulting token. */
    static void login(Config config, HttpTransport transport) throws IOException {
        GoogleAuthorizationCodeFlow flow = flow(config, transport);
        String state = randomToken();
        String verifier = randomToken();
        // Either the URL we were redirected to or the pasted text, whichever arrives first.
        var answer = new CompletableFuture<String>();

        // Port 0 lets the OS pick a free port; desktop-app clients may redirect to any loopback port.
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String redirectUri = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String url = redirectUri + exchange.getRequestURI();
            // Requests without our state (favicon fetches, callbacks forged by a third party)
            // are not the result of this login.
            boolean genuine = state.equals(new GenericUrl(url).getFirst("state"));
            byte[] page = (genuine ? "Authentication complete. You can close this tab and return to the terminal."
                            : "Invalid request.")
                    .getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(genuine ? 200 : 400, page.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(page);
            }
            if (genuine) answer.complete(url);
        });
        server.start();
        readPastedAnswer(answer);
        try {
            System.out.printf("""
                    Open this URL in a browser and log in:

                      %s

                    If the browser runs on this machine, authentication completes automatically.
                    If it runs on another machine, the browser will end on a "This site can't be reached" page.
                    Copy the URL from its address bar (it starts with %s), paste it here and press Enter.
                    > \
                    """,
                    flow.newAuthorizationUrl()
                            .setRedirectUri(redirectUri)
                            .setState(state)
                            // Without this, Google returns no refresh token from the second login onwards.
                            .set("prompt", "consent")
                            // PKCE (RFC 7636): a stolen authorization code is useless without the verifier.
                            .set("code_challenge", challenge(verifier))
                            .set("code_challenge_method", "S256")
                            .build(),
                    redirectUri);
            System.out.flush();

            GoogleTokenResponse token = flow.newTokenRequest(extractCode(answer.join(), state))
                    .setRedirectUri(redirectUri)
                    .set("code_verifier", verifier)
                    .execute();
            flow.createAndStoreCredential(token, USER);
            // The token store only restricts its directory; the file itself is created with default permissions.
            Config.protect(Config.TOKEN_FILE);
            System.out.println();
        } finally {
            server.stop(0);
        }
    }

    /** Loads the stored token. When the access token expires, the library refreshes and re-stores it. */
    static Credential credential(Config config, HttpTransport transport) throws IOException {
        Credential credential = flow(config, transport).loadCredential(USER);
        if (credential == null) {
            throw new CliException("not authenticated; run `javadrive auth` first");
        }
        return credential;
    }

    /**
     * Extracts the authorization code from what was received.
     *
     * @param answer the URL redirected to ({@code http://127.0.0.1:.../?code=...}), or the bare code
     */
    static String extractCode(String answer, String state) {
        if (!answer.startsWith("http")) return answer;

        GenericUrl url = new GenericUrl(answer);
        if (!state.equals(url.getFirst("state"))) {
            throw new CliException("the pasted URL does not belong to the login URL shown above");
        }
        if (!(url.getFirst("code") instanceof String code)) {
            throw new CliException("authentication was not completed: " + url.getFirst("error"));
        }
        return code;
    }

    /** The PKCE code_challenge (S256): BASE64URL(SHA-256(verifier)). */
    static String challenge(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("every Java runtime must provide SHA-256", e);
        }
    }

    /** 256 unguessable bits, used as the state and as the PKCE code_verifier. */
    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static GoogleAuthorizationCodeFlow flow(Config config, HttpTransport transport) throws IOException {
        // The full drive scope, because listing and downloading must also work for files this app did not create.
        return new GoogleAuthorizationCodeFlow.Builder(
                        transport, JSON, config.clientId(), config.clientSecret(), List.of(DriveScopes.DRIVE))
                // The store creates its directory readable by the owner only (700).
                .setDataStoreFactory(new FileDataStoreFactory(Config.TOKEN_DIR.toFile()))
                // Ask for a refresh token, so the user need not log in again each time the access token expires.
                .setAccessType("offline")
                .build();
    }

    /** Waits on another thread for the first non-blank line pasted into standard input. */
    private static void readPastedAnswer(CompletableFuture<String> answer) {
        Thread reader = new Thread(() -> {
            try {
                BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
                for (String line; (line = in.readLine()) != null; ) {
                    if (!line.isBlank()) {
                        answer.complete(line.strip());
                        return;
                    }
                }
                // Input is closed (no terminal attached): only the redirect can complete the login.
            } catch (IOException e) {
                answer.completeExceptionally(new UncheckedIOException(e));
            }
        });
        // If the redirect wins, this thread is still blocked on input and must not keep the process alive.
        reader.setDaemon(true);
        reader.start();
    }
}
