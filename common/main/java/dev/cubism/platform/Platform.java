package dev.cubism.platform;

import java.nio.file.Path;
import java.util.ServiceLoader;

/**
 * What the shared code needs from the mod loader. Each loader has one implementation, found as a service, because the
 * mixin config plugin asks for it before any entry point of the mod runs.
 */
public interface Platform {
	Platform INSTANCE = ServiceLoader.load(Platform.class, Platform.class.getClassLoader()).findFirst().orElseThrow();

	boolean isModLoaded(String id);

	/** False when the mod is not loaded. Each loader parses versions its own way. */
	boolean isModVersionBelow(String id, String version);

	Path gameDir();

	Path configDir();

	boolean isDevelopmentEnvironment();

	String modVersion();
}
