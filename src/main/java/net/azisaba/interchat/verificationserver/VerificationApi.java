package net.azisaba.interchat.verificationserver;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import org.slf4j.Logger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class VerificationApi implements AutoCloseable {
    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_RESPONSE_BYTES = 4096;

    private final URI base;
    private final String serviceToken;
    private final HttpClient client;
    private final Logger logger;

    VerificationApi(PluginConfig config, Path dataDirectory, Logger logger)
            throws GeneralSecurityException, IOException {
        this.base = config.apiBase();
        this.logger = logger;
        this.serviceToken = config.serviceTokenEnv.isBlank() ? null : PluginConfig.requiredEnv(config.serviceTokenEnv);
        if (serviceToken != null && !serviceToken.matches("[A-Za-z0-9._~+/-]+=*")) {
            throw new IllegalArgumentException("Invalid service Bearer token format");
        }
        this.client = HttpClient.newBuilder()
                .sslContext(sslContext(config, dataDirectory))
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    CompletableFuture<String> approve(String requestId, UUID minecraftUuid) {
        try {
            URI endpoint = base.resolve("internal/verification-requests/" + requestId + "/approve");
            HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(Map.of("minecraft_uuid", minecraftUuid.toString()))));
            if (serviceToken != null) {
                request.header("Authorization", "Bearer " + serviceToken);
            }

            var exchange = client.sendAsync(request.build(), HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofByteArray(), MAX_RESPONSE_BYTES));
            return exchange.copy().orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                    .handle((response, error) -> {
                        if (error != null) {
                            exchange.cancel(true);
                            logger.debug("InterChat approval transport failed.");
                            return null;
                        }
                        if (response.statusCode() != 200) {
                            logger.debug("InterChat approval returned HTTP {}.", response.statusCode());
                            return null;
                        }
                        return exchangeCode(response.body());
                    });
        } catch (RuntimeException exception) {
            logger.debug("Unable to start the InterChat approval request.");
            return CompletableFuture.completedFuture(null);
        }
    }

    private static String exchangeCode(byte[] body) {
        try {
            JsonObject response = GSON.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
            var code = response.getAsJsonPrimitive("exchange_code");
            var expires = response.getAsJsonPrimitive("expires_in");
            if (code == null || !code.isString() || expires == null || !expires.isNumber()) {
                return null;
            }
            int seconds = expires.getAsBigDecimal().intValueExact();
            String value = code.getAsString();
            return seconds > 0 && seconds <= 30 && VerificationProtocol.isCredential(value) ? value : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static SSLContext sslContext(PluginConfig config, Path directory)
            throws GeneralSecurityException, IOException {
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        char[] keyPassword = PluginConfig.requiredEnv(config.clientKeyStorePasswordEnv).toCharArray();
        try {
            KeyStore store = loadStore(directory.resolve(config.clientKeyStore), keyPassword);
            boolean hasPrivateKey = false;
            for (String alias : java.util.Collections.list(store.aliases())) {
                if (store.entryInstanceOf(alias, KeyStore.PrivateKeyEntry.class)) {
                    hasPrivateKey = true;
                    break;
                }
            }
            if (!hasPrivateKey) {
                throw new GeneralSecurityException("The client PKCS#12 store has no private key");
            }
            keys.init(store, keyPassword);
        } finally {
            Arrays.fill(keyPassword, '\0');
        }

        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        if (config.trustStore.isBlank()) {
            trust.init((KeyStore) null);
        } else {
            char[] password = PluginConfig.requiredEnv(config.trustStorePasswordEnv).toCharArray();
            try {
                trust.init(loadStore(directory.resolve(config.trustStore), password));
            } finally {
                Arrays.fill(password, '\0');
            }
        }

        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }

    private static KeyStore loadStore(Path path, char[] password) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(path)) {
            store.load(input, password);
        }
        return store;
    }

    @Override
    public void close() {
        client.shutdownNow();
    }
}
