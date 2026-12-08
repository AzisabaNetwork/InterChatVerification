package net.azisaba.interchat.verificationserver;

import com.velocitypowered.api.network.ProtocolState;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.InboundConnection;
import io.netty.channel.Channel;
import net.kyori.adventure.text.Component;

import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;

/** Login-phase access for Velocity 4.3.2. Its public API has no quiet login disconnect. */
final class VelocityLogin {
    private static final String PROXY = "com.velocitypowered.proxy.";

    private final Method delegatedConnection;
    private final Method getChannel;
    private final Method createDisconnect;
    private final Method closeWith;
    private final Object loginState;
    private final String cipherEncoder;

    VelocityLogin(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> inbound = loader.loadClass(PROXY + "connection.client.LoginInboundConnection");
        Class<?> connection = loader.loadClass(PROXY + "connection.MinecraftConnection");
        Class<?> state = loader.loadClass(PROXY + "protocol.StateRegistry");
        Class<?> packet = loader.loadClass(PROXY + "protocol.packet.DisconnectPacket");
        Class<?> channels = loader.loadClass(PROXY + "network.Connections");

        delegatedConnection = inbound.getDeclaredMethod("delegatedConnection");
        delegatedConnection.setAccessible(true);
        getChannel = connection.getMethod("getChannel");
        createDisconnect = packet.getMethod("create", Component.class, ProtocolVersion.class, state);
        closeWith = connection.getMethod("closeWith", Object.class);
        loginState = state.getField("LOGIN").get(null);
        cipherEncoder = (String) channels.getField("CIPHER_ENCODER").get(null);
    }

    Channel channel(InboundConnection inbound) throws ReflectiveOperationException {
        return (Channel) getChannel.invoke(delegatedConnection.invoke(inbound));
    }

    boolean isEncrypted(Channel channel) {
        return channel.pipeline().get(cipherEncoder) != null;
    }

    CompletableFuture<Void> disconnect(InboundConnection inbound, Channel channel,
                                       Component reason, boolean containsCode) {
        CompletableFuture<Void> closed = new CompletableFuture<>();
        channel.closeFuture().addListener(ignored -> closed.complete(null));
        channel.eventLoop().execute(() -> {
            if (!channel.isActive()) {
                return;
            }
            if (inbound.getProtocolState() != ProtocolState.LOGIN
                    || (containsCode && !isEncrypted(channel))) {
                channel.close();
                return;
            }
            try {
                Object packet = createDisconnect.invoke(null, reason, inbound.getProtocolVersion(), loginState);
                closeWith.invoke(delegatedConnection.invoke(inbound), packet);
            } catch (ReflectiveOperationException | RuntimeException exception) {
                // Reflection/encoder errors may contain the disconnect component.
                channel.close();
            }
        });
        return closed;
    }
}
