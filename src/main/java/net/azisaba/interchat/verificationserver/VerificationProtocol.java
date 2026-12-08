package net.azisaba.interchat.verificationserver;

import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import net.kyori.adventure.text.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

final class VerificationProtocol {
    static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.from("interchat:verify");
    static final byte VERSION = 1;
    static final Component FAILED = Component.translatable("interchat.verify.failed.v1", "InterChat verification failed.");
    private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9_-]{43}");

    private VerificationProtocol() {
    }

    static String requestId(byte[] payload) {
        if (payload == null || payload.length != 44 || payload[0] != VERSION) {
            return null;
        }
        String id = new String(payload, 1, 43, StandardCharsets.US_ASCII);
        return isCredential(id) ? id : null;
    }

    static boolean isCredential(String value) {
        return CREDENTIAL.matcher(value).matches()
                && Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(Base64.getUrlDecoder().decode(value)).equals(value);
    }

    static Component approved(String exchangeCode) {
        return Component.translatable("interchat.verify.approved.v1",
                "InterChat verification complete.", Component.text(exchangeCode));
    }
}
