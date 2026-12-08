package net.azisaba.interchat.verificationserver;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

public class PluginConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    String apiBaseUrl = "https://interchat.example.net/interchat/auth/v1";
    String clientKeyStore = "client.p12";
    String clientKeyStorePasswordEnv = "INTERCHAT_VERIFY_KEYSTORE_PASSWORD";
    String trustStore = "";
    String trustStorePasswordEnv = "INTERCHAT_VERIFY_TRUSTSTORE_PASSWORD";
    String serviceTokenEnv = "";
    public static PluginConfig load(Path dataDirectory) throws IOException {
        Files.createDirectories(dataDirectory);
        Path configFile = dataDirectory.resolve("config.json");
        if (Files.notExists(configFile)) {
            Files.writeString(configFile, GSON.toJson(new PluginConfig()) + System.lineSeparator(),
                    java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        try (var reader = Files.newBufferedReader(configFile)) {
            PluginConfig config = GSON.fromJson(reader, PluginConfig.class);
            if (config == null) {
                throw new IllegalArgumentException("Missing InterChat verification configuration");
            }
            return config;
        }
    }

    URI apiBase() {
        URI uri = URI.create(apiBaseUrl);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("apiBaseUrl must be an HTTPS base URL");
        }
        return URI.create(uri.toASCIIString().replaceAll("/+$", "") + "/");
    }

    static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing verification environment variable");
        }
        return value;
    }
}
