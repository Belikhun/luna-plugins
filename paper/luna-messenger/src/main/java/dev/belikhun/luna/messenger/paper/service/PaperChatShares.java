package dev.belikhun.luna.messenger.paper.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.inventory.tooltip.TooltipContext;
import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * This backend's half of the chat share keywords.
 *
 * The proxy owns the keywords and their formats and tells every backend which
 * ones exist. What only a backend can do happens here: resolve the placeholder
 * tokens a format uses, take a copy of the item or inventory being shown, and,
 * when the line comes back to be displayed, put the real item on the hover for
 * players who are on this server and so have the same items the sender has.
 *
 * A copy is kept in memory under a short id and nothing else leaves the server,
 * so an item's full data never has to fit through a plugin message. Players on
 * another server get the tooltip as text, which the proxy builds from the lines
 * sent along with the message.
 */
public final class PaperChatShares implements Listener {
	public static final String VIEW_COMMAND = "lmview";
	private static final String CONFIG_METADATA_KEY = "share.config";
	private static final int MAX_SNAPSHOTS = 300;
	private static final int MAX_TOOLTIP_CHARS = 12_000;
	private static final int MAX_VALUE_CHARS = 1024;
	private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();

	private final JavaPlugin plugin;
	private final Map<String, Snapshot> snapshots;
	private volatile List<Definition> definitions;
	private volatile List<String> alwaysKeys;

	private record Definition(String type, List<String> keywords, List<String> keys) {
	}

	private record Snapshot(String kind, UUID ownerId, String ownerName, ItemStack[] items) {
	}

	/** Marks an inventory as a view: nothing in it can be taken. */
	private static final class ViewHolder implements InventoryHolder {
		private Inventory inventory;

		@Override
		public Inventory getInventory() {
			return inventory;
		}
	}

	public PaperChatShares(JavaPlugin plugin) {
		this.plugin = plugin;
		this.snapshots = new LinkedHashMap<>(64, 0.75f, false) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<String, Snapshot> eldest) {
				return size() > MAX_SNAPSHOTS;
			}
		};
		this.definitions = List.of();
		this.alwaysKeys = List.of();
	}

	/**
	 * Take the share config if that is what this result carries.
	 *
	 * @return true when it was the config, and so is not a line to show anyone
	 */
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
			plugin.getLogger().warning("Không đọc được cấu hình chia sẻ chat từ proxy: " + exception.getMessage());
		}

		return true;
	}

	/**
	 * What this message needs from the backend, as values to send with it.
	 *
	 * Chat arrives off the main thread, where reading an inventory is not safe, so
	 * the copy is taken on the main thread and waited for.
	 */
	public Map<String, String> capture(Player player, String message) {
		Map<String, String> values = new LinkedHashMap<>();

		if (player == null || message == null || message.isBlank()) {
			return values;
		}

		Set<String> keys = new LinkedHashSet<>(alwaysKeys);
		Set<String> kinds = new LinkedHashSet<>();

		if (message.indexOf('[') >= 0) {
			for (Definition definition : definitions) {
				if (!containsKeyword(message, definition.keywords())) {
					continue;
				}

				if (definition.type().equals("text")) {
					keys.addAll(definition.keys());
				} else {
					kinds.add(definition.type());
				}
			}
		}

		if (!keys.isEmpty() && plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
			for (String key : keys) {
				try {
					String identifier = "%" + key + "%";
					String resolved = PlaceholderAPI.setPlaceholders(player, identifier);

					if (resolved != null && !resolved.isBlank() && !resolved.equals(identifier)) {
						values.put(key, resolved.length() > MAX_VALUE_CHARS ? resolved.substring(0, MAX_VALUE_CHARS) : resolved);
					}
				} catch (RuntimeException exception) {
					// one broken expansion must not cost the message
				}
			}
		}

		if (!kinds.isEmpty()) {
			try {
				if (Bukkit.isPrimaryThread()) {
					snapshot(player, kinds, values);
				} else {
					Bukkit.getScheduler().callSyncMethod(plugin, () -> {
						snapshot(player, kinds, values);
						return null;
					}).get(2, TimeUnit.SECONDS);
				}
			} catch (Exception exception) {
				plugin.getLogger().warning("Không chụp được vật phẩm để chia sẻ cho " + player.getName() + ": " + exception);
			}
		}

		return values;
	}

	private void snapshot(Player player, Set<String> kinds, Map<String, String> values) {
		if (!player.isOnline()) {
			return;
		}

		if (kinds.contains("item")) {
			ItemStack held = player.getInventory().getItemInMainHand();

			if (held.isEmpty()) {
				values.put("share.item.empty", "1");
			} else {
				ItemStack copy = held.clone();
				Component name = name(copy);

				values.put("share.item.id", store(new Snapshot("item", player.getUniqueId(), player.getName(), new ItemStack[] {copy})));
				values.put("share.item.count", Integer.toString(copy.getAmount()));
				values.put("share.item.name", GSON.serialize(name));
				values.put("share.item.plain", PlainTextComponentSerializer.plainText().serialize(name));
				values.put("share.item.tooltip", tooltip(copy, player, name));
			}
		}

		if (kinds.contains("inv")) {
			values.put("share.inv.id", store(new Snapshot("inv", player.getUniqueId(), player.getName(), copy(player.getInventory().getContents()))));
		}

		if (kinds.contains("ender")) {
			values.put("share.ender.id", store(new Snapshot("ender", player.getUniqueId(), player.getName(), copy(player.getEnderChest().getContents()))));
		}
	}

	/** The name as the item shows it, without the rarity colour the tooltip adds. */
	private static Component name(ItemStack stack) {
		try {
			return stack.effectiveName();
		} catch (Throwable throwable) {
			ItemMeta meta = stack.getItemMeta();

			if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
				return meta.displayName();
			}

			return Component.translatable(stack.translationKey());
		}
	}

	/** The tooltip the game itself would draw, as a json array of lines. */
	private static String tooltip(ItemStack stack, Player player, Component name) {
		List<Component> lines;

		try {
			lines = stack.computeTooltipLines(TooltipContext.create(), player);
		} catch (Throwable throwable) {
			lines = new ArrayList<>();
			lines.add(name);

			ItemMeta meta = stack.getItemMeta();

			if (meta != null && meta.lore() != null) {
				lines.addAll(meta.lore());
			}
		}

		JsonArray array = new JsonArray();
		int length = 0;

		for (Component line : lines) {
			JsonElement element = GSON.serializeToTree(line);

			length += element.toString().length();

			if (length > MAX_TOOLTIP_CHARS) {
				array.add(GSON.serializeToTree(Component.text("…", NamedTextColor.DARK_GRAY)));
				break;
			}

			array.add(element);
		}

		return array.toString();
	}

	/**
	 * Give an item share its real hover for the player about to read it.
	 *
	 * The fragment is found by its click, which names the snapshot; when this
	 * server holds that snapshot the viewer has the same items the sender does,
	 * so the game can draw the tooltip itself, mod and plugin lines included.
	 */
	public Component decorate(Component component) {
		if (component == null) {
			return Component.empty();
		}

		ClickEvent click = component.clickEvent();

		String command = click != null && click.action() == ClickEvent.Action.RUN_COMMAND ? commandOf(click) : "";

		if (command.startsWith("/" + VIEW_COMMAND + " ")) {
			Snapshot snapshot = find(command.substring(VIEW_COMMAND.length() + 2).trim());

			if (snapshot != null && snapshot.kind().equals("item")) {
				try {
					return component.hoverEvent(snapshot.items()[0].asHoverEvent());
				} catch (RuntimeException exception) {
					return component;
				}
			}

			return component;
		}

		List<Component> children = component.children();

		if (children.isEmpty()) {
			return component;
		}

		List<Component> decorated = new ArrayList<>(children.size());
		boolean changed = false;

		for (Component child : children) {
			Component result = decorate(child);

			changed |= result != child;
			decorated.add(result);
		}

		return changed ? component.children(decorated) : component;
	}

	/**
	 * The command a click runs. Adventure moved it from {@code value()} to a
	 * payload object, and the servers this jar runs on straddle that change, so
	 * the newer shape is tried first and the older one reached by name.
	 */
	private static String commandOf(ClickEvent click) {
		try {
			if (click.payload() instanceof ClickEvent.Payload.Text text) {
				return text.value();
			}

			return "";
		} catch (Throwable modernMissing) {
			try {
				return String.valueOf(ClickEvent.class.getMethod("value").invoke(click));
			} catch (ReflectiveOperationException exception) {
				return "";
			}
		}
	}

	public BasicCommand viewCommand() {
		return new BasicCommand() {
			@Override
			public void execute(CommandSourceStack source, String[] args) {
				if (source.getSender() instanceof Player player && args.length >= 1) {
					open(player, args[0]);
				}
			}
		};
	}

	private void open(Player viewer, String id) {
		Snapshot snapshot = find(id);

		if (snapshot == null) {
			viewer.sendRichMessage("<red>Không xem được: nội dung này đã hết hạn hoặc được chia sẻ từ máy chủ khác.</red>");
			return;
		}

		ViewHolder holder = new ViewHolder();
		ItemStack[] items = snapshot.items();
		ItemStack frame = frame();
		Inventory view;

		switch (snapshot.kind()) {
			case "item" -> {
				view = Bukkit.createInventory(holder, 27, Component.text("Xem Item"));

				for (int slot = 0; slot < 27; slot++) {
					view.setItem(slot, frame);
				}

				view.setItem(13, items[0].clone());
			}
			case "inv" -> {
				view = Bukkit.createInventory(holder, 54, Component.text("Túi đồ của " + snapshot.ownerName()));

				for (int slot = 0; slot < 18; slot++) {
					view.setItem(slot, frame);
				}

				view.setItem(0, head(snapshot));

				// helmet first, the order a player reads armour in
				for (int piece = 0; piece < 4; piece++) {
					view.setItem(2 + piece, item(items, 39 - piece));
				}

				view.setItem(7, item(items, 40));

				for (int slot = 9; slot < 36; slot++) {
					view.setItem(slot + 9, item(items, slot));
				}

				for (int slot = 0; slot < 9; slot++) {
					view.setItem(45 + slot, item(items, slot));
				}
			}
			default -> {
				int size = Math.max(9, Math.min(54, ((items.length + 8) / 9) * 9));

				view = Bukkit.createInventory(holder, size, Component.text("Rương Ender của " + snapshot.ownerName()));

				for (int slot = 0; slot < Math.min(size, items.length); slot++) {
					view.setItem(slot, item(items, slot));
				}
			}
		}

		holder.inventory = view;
		viewer.openInventory(view);
	}

	// a view is looked at, never used: every click and drag while one is open is
	// refused, the player's own half included, which leaves no way to move an
	// item across
	@EventHandler(priority = EventPriority.LOWEST)
	public void onClick(InventoryClickEvent event) {
		if (event.getView().getTopInventory().getHolder(false) instanceof ViewHolder) {
			event.setCancelled(true);
		}
	}

	@EventHandler(priority = EventPriority.LOWEST)
	public void onDrag(InventoryDragEvent event) {
		if (event.getView().getTopInventory().getHolder(false) instanceof ViewHolder) {
			event.setCancelled(true);
		}
	}

	private static ItemStack item(ItemStack[] items, int index) {
		return index < items.length && items[index] != null ? items[index].clone() : null;
	}

	private static ItemStack[] copy(ItemStack[] contents) {
		ItemStack[] copy = new ItemStack[contents.length];

		for (int index = 0; index < contents.length; index++) {
			copy[index] = contents[index] == null ? null : contents[index].clone();
		}

		return copy;
	}

	private static ItemStack frame() {
		ItemStack pane = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);

		pane.editMeta(meta -> {
			meta.displayName(Component.text(" "));

			try {
				meta.setHideTooltip(true);
			} catch (Throwable ignored) {
				// older api: the blank name is enough
			}
		});

		return pane;
	}

	private static ItemStack head(Snapshot snapshot) {
		ItemStack head = new ItemStack(Material.PLAYER_HEAD);

		head.editMeta(SkullMeta.class, meta -> {
			meta.displayName(Component.text(snapshot.ownerName(), NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));

			Player online = Bukkit.getPlayer(snapshot.ownerId());

			if (online != null) {
				meta.setPlayerProfile(online.getPlayerProfile());
			}
		});

		return head;
	}

	private String store(Snapshot snapshot) {
		String id = Long.toString(ThreadLocalRandom.current().nextLong(Long.MAX_VALUE), 36).toLowerCase(Locale.ROOT);

		id = (id + "0000000000").substring(0, 10);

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

	private static boolean containsKeyword(String message, List<String> keywords) {
		String lower = message.toLowerCase(Locale.ROOT);

		for (String keyword : keywords) {
			if (lower.contains(keyword)) {
				return true;
			}
		}

		return false;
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
