package dev.belikhun.luna.messenger.forge.bootstrap;

import dev.belikhun.luna.messenger.mc.share.ModChatShares;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * Chat shares on Forge 1.20.1: the two calls whose shape belongs to this game
 * line, and the names of Timeless and Classics Zero items.
 */
final class ForgeChatShares extends ModChatShares {
	/**
	 * TaC:Z's item families, as the api class that recognises a stack, the method
	 * that reads its id, and the lookup for that id's index.
	 */
	private static final String[][] TACZ_FAMILIES = {
		{"com.tacz.guns.api.item.IGun", "getIGunOrNull", "getGunId", "getCommonGunIndex"},
		{"com.tacz.guns.api.item.IAmmo", "getIAmmoOrNull", "getAmmoId", "getCommonAmmoIndex"},
		{"com.tacz.guns.api.item.IAttachment", "getIAttachmentOrNull", "getAttachmentId", "getCommonAttachmentIndex"},
	};

	private volatile boolean taczAbsent;

	ForgeChatShares(BiFunction<ServerPlayer, String, String> placeholderResolver) {
		super(placeholderResolver);
	}

	@Override
	protected List<Component> tooltipLines(ServerPlayer player, ItemStack stack) {
		return stack.getTooltipLines(player, TooltipFlag.Default.NORMAL);
	}

	@Override
	protected String toJson(ServerPlayer player, Component component) {
		return Component.Serializer.toJson(component);
	}

	/**
	 * TaC:Z has one item for every gun, one for every ammo and one for every
	 * attachment, and names each on the client from its gun pack. The server
	 * loads the same packs, so the name's language key is read from there;
	 * without this every gun is "item.tacz.modern_kinetic_gun" in chat.
	 *
	 * Reached by name so the mod stays optional: where it is not installed the
	 * first lookup fails and nothing is tried again.
	 */
	@Override
	protected Component nameOverride(ItemStack stack) {
		if (taczAbsent || stack.hasCustomHoverName()) {
			return null;
		}

		try {
			Class<?> timeless = Class.forName("com.tacz.guns.api.TimelessAPI");

			for (String[] family : TACZ_FAMILIES) {
				Class<?> api = Class.forName(family[0]);
				Object handle = api.getMethod(family[1], ItemStack.class).invoke(null, stack);

				if (handle == null) {
					continue;
				}

				Object id = api.getMethod(family[2], ItemStack.class).invoke(handle, stack);
				Optional<?> index = (Optional<?>) timeless.getMethod(family[3], ResourceLocation.class).invoke(null, id);

				if (index.isEmpty()) {
					return null;
				}

				Object pojo = index.get().getClass().getMethod("getPojo").invoke(index.get());
				Object name = pojo.getClass().getMethod("getName").invoke(pojo);

				return name == null || name.toString().isBlank() ? null : Component.translatable(name.toString());
			}
		} catch (ClassNotFoundException exception) {
			taczAbsent = true;
		} catch (Throwable throwable) {
			// a TaC:Z build shaped differently: the item's own name is used
		}

		return null;
	}
}
