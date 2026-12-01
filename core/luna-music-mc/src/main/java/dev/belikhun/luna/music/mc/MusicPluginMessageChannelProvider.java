package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.api.messaging.PluginMessageChannelDescriptor;
import dev.belikhun.luna.core.api.messaging.PluginMessageChannelProvider;
import dev.belikhun.luna.core.api.messaging.PluginMessageTransportType;

import java.util.List;

/**
 * The proxy channels luna-music listens on. Forge only builds a network channel
 * for what a provider declares when mods load, so a channel missing here is
 * dropped on arrival however the handler is registered later.
 */
public final class MusicPluginMessageChannelProvider implements PluginMessageChannelProvider {
	@Override
	public List<PluginMessageChannelDescriptor> descriptors() {
		return List.of(PluginMessageChannelDescriptor.of(PackHolders.CHANNEL, PluginMessageTransportType.CUSTOM_PAYLOAD_FALLBACK));
	}
}
