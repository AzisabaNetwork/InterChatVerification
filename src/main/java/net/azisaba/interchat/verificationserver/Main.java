package net.azisaba.interchat.verificationserver;

import com.google.inject.Inject;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.ResultedEvent.ComponentResult;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.LoginPhaseConnection;
import com.velocitypowered.api.proxy.ProxyServer;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

public class Main {
    private static final AttributeKey<String> REQUEST_ID = AttributeKey.valueOf(Main.class, "requestId");
    private static final Component UNAVAILABLE = Component.text("InterChat verification is unavailable.");
    private static final Component MOD_REQUIRED = Component.text("Connect using the InterChat verification flow.");

    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;
    private volatile VerificationApi api;
    private VelocityLogin login;

    @Inject
    public Main(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        try {
            PluginConfig config = PluginConfig.load(dataDirectory);
            if (!server.getConfiguration().isOnlineMode() || server.getConfiguration().getLoginRatelimit() <= 0) {
                logger.error("InterChat verification requires online-mode=true and a positive login-ratelimit.");
                return;
            }
            login = new VelocityLogin(server.getClass().getClassLoader());
            api = new VerificationApi(config, dataDirectory, logger);
            logger.info("InterChat verification is ready.");
        } catch (Exception | LinkageError exception) {
            logger.error("Unable to initialize InterChat verification ({}). Check config.json, TLS stores, "
                    + "environment variables and the Velocity build.", exception.getClass().getSimpleName());
        }
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void onPreLogin(PreLoginEvent event) {
        if (api == null || !server.getConfiguration().isOnlineMode()) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(UNAVAILABLE));
            return;
        }
        if (!event.getResult().isAllowed()) {
            return;
        }
        if (!(event.getConnection() instanceof LoginPhaseConnection connection)
                || connection.getProtocolVersion().lessThan(ProtocolVersion.MINECRAFT_1_13)) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(MOD_REQUIRED));
            return;
        }
        try {
            Channel channel = login.channel(connection);
            connection.sendLoginPluginMessage(VerificationProtocol.CHANNEL, new byte[]{VerificationProtocol.VERSION},
                    payload -> {
                        String requestId = VerificationProtocol.requestId(payload);
                        if (requestId == null) {
                            login.disconnect(connection, channel, MOD_REQUIRED, false);
                        } else {
                            channel.attr(REQUEST_ID).set(requestId);
                        }
                    });
            event.setResult(PreLoginEvent.PreLoginComponentResult.forceOnlineMode());
        } catch (ReflectiveOperationException | RuntimeException exception) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(UNAVAILABLE));
        }
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public EventTask onProfile(GameProfileRequestEvent event) {
        VerificationApi approvalApi = api;
        if (approvalApi == null) {
            return null;
        }
        InboundConnection connection = event.getConnection();
        Channel channel;
        try {
            channel = login.channel(connection);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            logger.error("Unable to access the Velocity login connection.");
            return null;
        }
        String requestId = channel.attr(REQUEST_ID).getAndSet(null);
        if (!channel.isActive()) {
            return null;
        }
        if (requestId == null || !event.isOnlineMode() || !server.getConfiguration().isOnlineMode()
                || !login.isEncrypted(channel)) {
            return EventTask.resumeWhenComplete(login.disconnect(connection, channel, VerificationProtocol.FAILED, false));
        }

        return EventTask.withContinuation(continuation -> {
            CompletableFuture<String> approval = approvalApi.approve(requestId, event.getOriginalProfile().getId());
            approval.handle((code, error) -> code == null
                    ? login.disconnect(connection, channel, VerificationProtocol.FAILED, false)
                    : login.disconnect(connection, channel, VerificationProtocol.approved(code), true))
                    .thenCompose(closed -> closed)
                    .whenComplete((ignored, error) -> continuation.resume());
        });
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void onLogin(LoginEvent event) {
        // A dedicated verification proxy never completes a normal login.
        event.setResult(ComponentResult.denied(UNAVAILABLE));
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        VerificationApi approvalApi = api;
        api = null;
        if (approvalApi != null) {
            approvalApi.close();
        }
    }
}
