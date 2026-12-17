package dev.belikhun.luna.skins.neoforge;

import dev.belikhun.luna.core.api.messaging.PluginMessageChannelDescriptor;
import dev.belikhun.luna.core.api.messaging.PluginMessageChannelProvider;
import dev.belikhun.luna.core.api.messaging.PluginMessageTransportType;

import java.util.List;

/**
 * Lets luna-core-messaging register a raw neoforge channel for skin refreshes, so
 * they still arrive over the player's connection when AMQP is down.
 */
public final class SkinsPluginMessageChannelProvider implements PluginMessageChannelProvider {
	@Override
	public List<PluginMessageChannelDescriptor> descriptors() {
		return List.of(PluginMessageChannelDescriptor.of(LunaSkinsNeoForgeMod.CHANNEL, PluginMessageTransportType.CUSTOM_PAYLOAD_FALLBACK));
	}
}
