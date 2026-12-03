package dev.belikhun.luna.messenger.mc.share;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.belikhun.luna.core.mc.text.LunaTextComponents;
import dev.belikhun.luna.core.mc.ui.LunaChestMenuBase;
import dev.belikhun.luna.core.mc.ui.LunaItems;
import dev.belikhun.luna.core.mc.ui.LunaMenuHost;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiFunction;

/**
 * The chat share support for the game lines whose hover and click events are
 * still plain constructors: 1.20 through 1.21.4, which is every Forge and
 * NeoForge server luna runs.
 *
 * It does three things a backend has to do itself. It resolves the placeholder
 * tokens the proxy's formats use and copies the item or inventory being shown.
 * It renders the proxy's lines with their hovers and clicks, which the shared
 * text converter leaves out because their shape moved between game lines. And
 * it puts the real item on a share's hover for players on this server, who have
 * the same mods the sender has and so can draw its tooltip themselves.
 *
 * The two calls that differ between 1.20.1 and 1.21.1, a stack's tooltip and a
 * component's json, are left to the loader.
 */
public abstract class ModChatShares implements ChatShareHooks {
	public static final String VIEW_COMMAND = "lmview";
	private static final String CONFIG_METADATA_KEY = "share.config";
	private static final int MAX_SNAPSHOTS = 300;
	private static final int MAX_TOOLTIP_CHARS = 12_000;
	private static final int MAX_VALUE_CHARS = 1024;
	private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

	private final BiFunction<ServerPlayer, String, String> placeholderResolver;
	private final Map<String, Snapshot> snapshots;
	private final LunaMenuHost itemHost;
	private final LunaMenuHost inventoryHost;
	private final LunaMenuHost enderHost;
	private volatile List<Definition> definitions;
	private volatile List<String> alwaysKeys;

	private record Definition(String type, List<String> keywords, List<String> keys) {
	}

	private record Snapshot(String kind, String ownerName, ItemStack[] items) {
	}

	/**
	 * @param placeholderResolver resolves {@code %ns_key%} for a player; null, blank
	 *                            or the identifier itself all mean "nothing answers"
	 */
	protected ModChatShares(BiFunction<ServerPlayer, String, String> placeholderResolver) {
		this.placeholderResolver = placeholderResolver;
		this.snapshots = new LinkedHashMap<>(64, 0.75f, false) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<String, Snapshot> eldest) {
				return size() > MAX_SNAPSHOTS;
			}
		};
		this.itemHost = new LunaMenuHost(3);
		this.inventoryHost = new LunaMenuHost(6);
		this.enderHost = new LunaMenuHost(3);
		this.definitions = List.of();
		this.alwaysKeys = List.of();
	}

	/** The tooltip the game draws for this stack, name line first. */
	protected abstract List<Component> tooltipLines(ServerPlayer player, ItemStack stack);

	/** Chat json for a component, in the form this game line writes it. */
	protected abstract String toJson(ServerPlayer player, Component component);

	/**
	 * A name the server knows better than the item does, or null.
	 *
	 * Some mods keep one item for a whole family and name each member on the
	 * client from data the server also has; the item's own name is then the
	 * family's and useless in chat.
	 */
	protected Component nameOverride(ItemStack stack) {
		return null;
	}

	/** Register {@code /lmview <id>}, which a share's click runs. */
	public static void registerCommand(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal(VIEW_COMMAND)
			.then(Commands.argument("id", StringArgumentType.word())
				.executes(context -> {
					ServerPlayer player = context.getSource().getPlayer();

					if (player != null && ACTIVE.get() instanceof ModChatShares shares) {
						shares.open(player, StringArgumentType.getString(context, "id"));
					}

					return 1;
				})));
	}

	@Override
	public boolean acceptConfig(Map<String, String> metadata) {
		String json = metadata == null ? null : metadata.get(CONFIG_METADATA_KEY);

		if (json == null) {
			return false;
		}

		try {
			JsonObject root = JsonParser.parseString(json).getAsJsonObject();
			List<Definition> parsed = new ArrayList<>();

			for (JsonElement element : root.getAsJsonArray("defs")) {
				JsonObject definition = element.getAsJsonObject();

				parsed.add(new Definition(definition.get("t").getAsString(), strings(definition.getAsJsonArray("k")), strings(definition.getAsJsonArray("p"))));
			}

			definitions = List.copyOf(parsed);
			alwaysKeys = strings(root.getAsJsonArray("always"));
		} catch (RuntimeException exception) {
			// a config this build cannot read leaves the last good one in place
		}

		return true;
	}

	@Override
	public Map<String, String> capture(ServerPlayer player, String message) {
		Map<String, String> values = new LinkedHashMap<>();

		if (player == null || message == null || message.isBlank()) {
			return values;
		}

		Set<String> keys = new LinkedHashSet<>(alwaysKeys);
		Set<String> kinds = new LinkedHashSet<>();

		if (message.indexOf('[') >= 0) {
			String lower = message.toLowerCase(Locale.ROOT);

			for (Definition definition : definitions) {
				if (definition.keywords().stream().noneMatch(lower::contains)) {
					continue;
				}

				if (definition.type().equals("text")) {
					keys.addAll(definition.keys());
				} else {
					kinds.add(definition.type());
				}
			}
		}

		if (placeholderResolver != null) {
			for (String key : keys) {
				try {
					String identifier = "%" + key + "%";
					String resolved = placeholderResolver.apply(player, identifier);

					if (resolved != null && !resolved.isBlank() && !resolved.equals(identifier)) {
						values.put(key, resolved.length() > MAX_VALUE_CHARS ? resolved.substring(0, MAX_VALUE_CHARS) : resolved);
					}
				} catch (RuntimeException exception) {
					// one placeholder that throws must not cost the message
				}
			}
		}

		try {
			snapshot(player, kinds, values);
		} catch (Throwable throwable) {
			// a mod's item that cannot be described is shown as the keyword instead
		}

		return values;
	}

	private void snapshot(ServerPlayer player, Set<String> kinds, Map<String, String> values) {
		if (kinds.contains("item")) {
			ItemStack held = player.getMainHandItem();

			if (held.isEmpty()) {
				values.put("share.item.empty", "1");
			} else {
				ItemStack copy = held.copy();
				Component override = nameOverride(copy);
				Component name = override == null ? copy.getHoverName() : override;

				values.put("share.item.id", store(new Snapshot("item", player.getScoreboardName(), new ItemStack[] {copy})));
				values.put("share.item.count", Integer.toString(copy.getCount()));
				values.put("share.item.name", toJson(player, name));
				values.put("share.item.plain", name.getString());
				values.put("share.item.tooltip", tooltip(player, copy, name, override != null));
			}
		}

		if (kinds.contains("inv")) {
			values.put("share.inv.id", store(new Snapshot("inv", player.getScoreboardName(), copy(player.getInventory()))));
		}

		if (kinds.contains("ender")) {
			values.put("share.ender.id", store(new Snapshot("ender", player.getScoreboardName(), copy(player.getEnderChestInventory()))));
		}
	}

	/**
	 * The tooltip as a json array of lines, for players who are not on this server.
	 *
	 * A dedicated server draws less than a client would - mods add lines from
	 * client code - and a mod's tooltip can reach for a class a server does not
	 * have, so anything it throws falls back to the name alone.
	 */
	private String tooltip(ServerPlayer player, ItemStack stack, Component name, boolean nameOverridden) {
		List<Component> lines;

		try {
			lines = new ArrayList<>(tooltipLines(player, stack));
		} catch (Throwable throwable) {
			lines = new ArrayList<>();
		}

		if (lines.isEmpty()) {
			lines.add(name);
		} else if (nameOverridden) {
			lines.set(0, name);
		}

		JsonArray array = new JsonArray();
		int length = 0;

		for (Component line : lines) {
			String json;

			try {
				json = toJson(player, line);
			} catch (Throwable throwable) {
				continue;
			}

			length += json.length();

			if (length > MAX_TOOLTIP_CHARS) {
				break;
			}

			array.add(JsonParser.parseString(json));
		}

		return array.toString();
	}

	@Override
	public Component render(String miniMessage) {
		if (miniMessage == null || miniMessage.isBlank()) {
			return Component.empty();
		}

		try {
			return convert(MINI_MESSAGE.deserialize(miniMessage));
		} catch (Throwable throwable) {
			return LunaTextComponents.mini(miniMessage);
		}
	}

	private MutableComponent convert(net.kyori.adventure.text.Component source) {
		MutableComponent converted = leaf(source);
		Style style = style(source.style());
		net.kyori.adventure.text.event.ClickEvent click = source.clickEvent();
		net.kyori.adventure.text.event.HoverEvent<?> hover = source.hoverEvent();

		if (click != null) {
			try {
				style = style.withClickEvent(new ClickEvent(ClickEvent.Action.valueOf(click.action().name()), click.value()));
			} catch (IllegalArgumentException exception) {
				// an action this game line does not have is dropped
			}
		}

		if (hover != null && hover.value() instanceof net.kyori.adventure.text.Component text) {
			style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, convert(text)));
		}

		// a share names its snapshot in its click; when this server holds it, the
		// viewer has the sender's mods and can draw the real tooltip
		if (click != null && click.value().startsWith("/" + VIEW_COMMAND + " ")) {
			Snapshot snapshot = find(click.value().substring(VIEW_COMMAND.length() + 2).trim());

			if (snapshot != null && snapshot.kind().equals("item")) {
				style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(snapshot.items()[0])));
			}
		}

		converted.setStyle(style);

		for (net.kyori.adventure.text.Component child : source.children()) {
			converted.append(convert(child));
		}

		return converted;
	}

	private MutableComponent leaf(net.kyori.adventure.text.Component component) {
		if (component instanceof TextComponent text) {
			return Component.literal(text.content());
		}

		if (component instanceof TranslatableComponent translatable) {
			Object[] arguments = translatable.arguments().stream()
				.map(argument -> (Object) convert(argument.asComponent()))
				.toArray();

			return translatable.fallback() == null
				? Component.translatable(translatable.key(), arguments)
				: Component.translatableWithFallback(translatable.key(), translatable.fallback(), arguments);
		}

		return Component.empty();
	}

	private static Style style(net.kyori.adventure.text.format.Style source) {
		Style style = Style.EMPTY;

		if (source.color() != null) {
			style = style.withColor(TextColor.fromRgb(source.color().value()));
		}

		for (TextDecoration decoration : TextDecoration.values()) {
			TextDecoration.State state = source.decoration(decoration);

			if (state == TextDecoration.State.NOT_SET) {
				continue;
			}

			Boolean value = state == TextDecoration.State.TRUE;

			style = switch (decoration) {
				case BOLD -> style.withBold(value);
				case ITALIC -> style.withItalic(value);
				case UNDERLINED -> style.withUnderlined(value);
				case STRIKETHROUGH -> style.withStrikethrough(value);
				case OBFUSCATED -> style.withObfuscated(value);
			};
		}

		return style;
	}

	private void open(ServerPlayer viewer, String id) {
		Snapshot snapshot = find(id);

		if (snapshot == null) {
			viewer.sendSystemMessage(LunaTextComponents.mini("<red>Không xem được: nội dung này đã hết hạn hoặc được chia sẻ từ máy chủ khác.</red>"));
			return;
		}

		ItemStack[] items = snapshot.items();

		switch (snapshot.kind()) {
			case "item" -> itemHost.open(viewer, Component.literal("Xem Item"), menu -> {
				frame(menu, 0, 27);
				menu.setDecoration(13, items[0]);
			});
			case "inv" -> inventoryHost.open(viewer, Component.literal("Túi đồ của " + snapshot.ownerName()), menu -> {
				frame(menu, 0, 18);
				menu.setDecoration(0, LunaItems.of("player_head", "<yellow>" + snapshot.ownerName(), List.of()));

				// helmet first, the order a player reads armour in
				for (int piece = 0; piece < 4; piece++) {
					menu.setDecoration(2 + piece, item(items, 39 - piece));
				}

				menu.setDecoration(7, item(items, 40));

				for (int slot = 9; slot < 36; slot++) {
					menu.setDecoration(slot + 9, item(items, slot));
				}

				for (int slot = 0; slot < 9; slot++) {
					menu.setDecoration(45 + slot, item(items, slot));
				}
			});
			default -> enderHost.open(viewer, Component.literal("Rương Ender của " + snapshot.ownerName()), menu -> {
				for (int slot = 0; slot < Math.min(27, items.length); slot++) {
					menu.setDecoration(slot, item(items, slot));
				}
			});
		}
	}

	private static void frame(LunaChestMenuBase menu, int from, int to) {
		ItemStack pane = LunaItems.of("black_stained_glass_pane", " ", List.of());

		for (int slot = from; slot < to; slot++) {
			menu.setDecoration(slot, pane);
		}
	}

	private static ItemStack item(ItemStack[] items, int index) {
		return index < items.length && items[index] != null ? items[index] : ItemStack.EMPTY;
	}

	private static ItemStack[] copy(Container container) {
		ItemStack[] copy = new ItemStack[container.getContainerSize()];

		for (int index = 0; index < copy.length; index++) {
			copy[index] = container.getItem(index).copy();
		}

		return copy;
	}

	private String store(Snapshot snapshot) {
		String id = (Long.toString(ThreadLocalRandom.current().nextLong(Long.MAX_VALUE), 36).toLowerCase(Locale.ROOT) + "0000000000").substring(0, 10);

		synchronized (snapshots) {
			snapshots.put(id, snapshot);
		}

		return id;
	}

	private Snapshot find(String id) {
		synchronized (snapshots) {
			return snapshots.get(id);
		}
	}

	private static List<String> strings(JsonArray array) {
		List<String> output = new ArrayList<>();

		if (array != null) {
			for (JsonElement element : array) {
				output.add(element.getAsString());
			}
		}

		return List.copyOf(output);
	}
}
