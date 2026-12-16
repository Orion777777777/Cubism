package dev.cubism.client.platform;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import java.util.ServiceLoader;

/** What the shared client code needs from the mod loader, found as a service like {@link dev.cubism.platform.Platform}. */
public interface ClientPlatform {
	ClientPlatform INSTANCE = ServiceLoader.load(ClientPlatform.class, ClientPlatform.class.getClassLoader()).findFirst().orElseThrow();

	/** True when the server of the current connection takes this payload. */
	boolean canSendToServer(CustomPacketPayload.Type<?> type);
}
