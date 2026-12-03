package dev.belikhun.luna.messenger.neoforge.bootstrap;

import dev.belikhun.luna.messenger.mc.share.ModChatShares;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.List;
import java.util.function.BiFunction;

/** Chat shares on NeoForge 1.21.1: the two calls whose shape belongs to this game line. */
final class NeoForgeChatShares extends ModChatShares {
	NeoForgeChatShares(BiFunction<ServerPlayer, String, String> placeholderResolver) {
		super(placeholderResolver);
	}

	@Override
	protected List<Component> tooltipLines(ServerPlayer player, ItemStack stack) {
		return stack.getTooltipLines(Item.TooltipContext.of(player.level()), player, TooltipFlag.Default.NORMAL);
	}

	@Override
	protected String toJson(ServerPlayer player, Component component) {
		return Component.Serializer.toJson(component, player.registryAccess());
	}
}
