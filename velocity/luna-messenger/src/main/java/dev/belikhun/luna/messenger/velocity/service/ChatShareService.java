package dev.belikhun.luna.messenger.velocity.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the share keywords in a chat line ({@code [i]}, {@code [inv]},
 * {@code [ping]}, {@code [/spawn]}...) into the rich fragments they stand for.
 *
 * The message body is plain text with legacy colour codes, and it is escaped
 * into MiniMessage after this runs, so a fragment cannot simply be written into
 * it. Instead each keyword is swapped for a private-use marker that survives the
 * escaping untouched, and {@link Prepared#splice} puts the fragments in once the
 * body is MiniMessage. A fragment is built as a component and serialized, which
 * is what keeps a quote in an item's name from ending a hover early.
 *
 * What the proxy cannot know arrives in the sender's backend values: the item's
 * name and tooltip, the id its backend filed the snapshot under, and whichever
 * {@code %tokens%} the configured formats use. A keyword whose values did not
 * arrive is left as the player typed it: that server cannot answer it, and
 * showing the raw keyword says so better than an empty bracket.
 */
public final class ChatShareService {
	/** What a result carries when it is the share config rather than a line to show. */
	public static final String CONFIG_METADATA_KEY = "share.config";
	public static final String VIEW_COMMAND = "lmview";

	private static final char OPEN = '\uE000';
	private static final char CLOSE = '\uE001';
	private static final String NAME_SLOT = "\uE002";
	private static final int MAX_TOOLTIP_LINES = 80;
	private static final MiniMessage MM = MiniMessage.miniMessage();
	private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();
	private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
	private static final Pattern TOKEN = Pattern.compile("%([A-Za-z][^%<>]{0,160})%");
	private static final Pattern COMMAND = Pattern.compile("\\[(/[^\\[\\]\\uE000-\\uE002]{1,200})]");
	private static final Pattern SNAPSHOT_ID = Pattern.compile("[a-z0-9]{4,24}");

	/** Tokens the proxy answers itself; a backend is never asked for these. */
	private static final Set<String> BUILT_IN = Set.of("player_name", "sender_name", "server_name", "ping", "ping_colored", "command", "item", "amount");

	private ChatShareService() {
	}

	/**
	 * A message with its keywords lifted out.
	 *
	 * @param tokenized the text with a marker where each fragment goes
	 * @param notices   lines for the sender alone, such as "your hand is empty"
	 */
	public record Prepared(String tokenized, List<String> fragments, List<String> plains, List<String> notices) {
		/** Put the fragments into the body once it has been turned into MiniMessage. */
		public String splice(String mini) {
			return replaceMarkers(mini, fragments);
		}

		/** The message as plain text, for Discord and anything else that cannot hover. */
		public String plain() {
			return replaceMarkers(tokenized, plains);
		}

		private static String replaceMarkers(String text, List<String> values) {
			if (values.isEmpty() || text == null) {
				return text == null ? "" : text;
			}

			String output = text;

			for (int index = 0; index < values.size(); index++) {
				output = output.replace(OPEN + Integer.toString(index) + CLOSE, values.get(index));
			}

			return output;
		}
	}

	private record Match(int length, Component fragment, String plain) {
	}

	public static Prepared prepare(ChatShareConfig config, Player sender, String raw, Map<String, String> backendValues, UnaryOperator<String> legacyToMini) {
		String text = raw == null ? "" : raw.replace(OPEN, ' ').replace(CLOSE, ' ').replace(NAME_SLOT, " ");

		if (config == null || !config.enabled() || sender == null || text.indexOf('[') < 0) {
			return new Prepared(text, List.of(), List.of(), List.of());
		}

		Map<String, String> backend = backendValues == null ? Map.of() : backendValues;
		StringBuilder tokenized = new StringBuilder(text.length());
		List<String> fragments = new ArrayList<>();
		List<String> plains = new ArrayList<>();
		Set<String> notices = new LinkedHashSet<>();
		int index = 0;

		while (index < text.length()) {
			char current = text.charAt(index);
			Match match = current == '[' && fragments.size() < config.maxPerMessage()
				? match(config, sender, text, index, backend, notices, legacyToMini)
				: null;

			if (match == null) {
				tokenized.append(current);
				index++;
				continue;
			}

			tokenized.append(OPEN).append(fragments.size()).append(CLOSE);
			fragments.add(MM.serialize(match.fragment()));
			plains.add(match.plain());
			index += match.length();
		}

		return new Prepared(tokenized.toString(), List.copyOf(fragments), List.copyOf(plains), List.copyOf(notices));
	}

	private static Match match(
		ChatShareConfig config,
		Player sender,
		String text,
		int at,
		Map<String, String> backend,
		Set<String> notices,
		UnaryOperator<String> legacyToMini
	) {
		try {
			if (config.command().enabled()) {
				Matcher command = COMMAND.matcher(text).region(at, text.length());

				if (command.lookingAt()) {
					return new Match(command.end() - at, commandFragment(config.command(), command.group(1).trim()), "[" + command.group(1).trim() + "]");
				}
			}

			int length = keywordAt(config.item().keywords(), text, at);

			if (config.item().enabled() && length > 0) {
				Component fragment = itemFragment(config.item(), sender, backend, notices);
				return fragment == null ? null : new Match(length, fragment, itemPlain(backend));
			}

			length = keywordAt(config.inventory().keywords(), text, at);

			if (config.inventory().enabled() && length > 0) {
				return containerMatch(config.inventory(), sender, backend.get("share.inv.id"), length);
			}

			length = keywordAt(config.enderChest().keywords(), text, at);

			if (config.enderChest().enabled() && length > 0) {
				return containerMatch(config.enderChest(), sender, backend.get("share.ender.id"), length);
			}

			for (ChatShareConfig.TextShare share : config.placeholders()) {
				length = keywordAt(share.keywords(), text, at);

				if (length > 0) {
					Component fragment = textFragment(share, sender, backend, legacyToMini);
					return fragment == null ? null : new Match(length, fragment, PLAIN.serialize(fragment));
				}
			}
		} catch (RuntimeException exception) {
			// a format an operator mistyped must cost one keyword, not the message
			return null;
		}

		return null;
	}

	private static int keywordAt(List<String> keywords, String text, int at) {
		for (String keyword : keywords) {
			if (text.regionMatches(true, at, keyword, 0, keyword.length())) {
				return keyword.length();
			}
		}

		return 0;
	}

	private static Component commandFragment(ChatShareConfig.CommandShare config, String command) {
		Component fragment = MM.deserialize(tags(config.format()), Placeholder.unparsed("command", command));

		if (!config.hover().isBlank()) {
			fragment = fragment.hoverEvent(HoverEvent.showText(MM.deserialize(tags(config.hover()), Placeholder.unparsed("command", command))));
		}

		ClickEvent click = click(config.action(), command);

		return click == null ? fragment : fragment.clickEvent(click);
	}

	private static Component itemFragment(ChatShareConfig.ItemShare config, Player sender, Map<String, String> backend, Set<String> notices) {
		if ("1".equals(backend.get("share.item.empty"))) {
			if (!config.emptyMessage().isBlank()) {
				notices.add(config.emptyMessage());
			}

			return null;
		}

		String id = snapshotId(backend.get("share.item.id"));

		if (id == null) {
			return null;
		}

		int count = count(backend);
		Component name = component(backend.get("share.item.name"));

		if (name == null) {
			name = Component.text(backend.getOrDefault("share.item.plain", "?"));
		}

		Component fragment = MM.deserialize(
			tags(count > 1 ? config.format() : config.singularFormat()),
			TagResolver.resolver(
				Placeholder.component("item", name),
				Placeholder.unparsed("amount", Integer.toString(count)),
				Placeholder.unparsed("player_name", sender.getUsername())
			)
		);
		Component tooltip = tooltip(backend.get("share.item.tooltip"));

		return fragment
			.hoverEvent(HoverEvent.showText(tooltip == null ? name : tooltip))
			.clickEvent(ClickEvent.runCommand("/" + VIEW_COMMAND + " " + id));
	}

	private static String itemPlain(Map<String, String> backend) {
		int count = count(backend);
		String name = backend.getOrDefault("share.item.plain", "");

		if (name.isBlank()) {
			Component parsed = component(backend.get("share.item.name"));
			name = parsed == null ? "?" : PLAIN.serialize(parsed);
		}

		return "[" + name + (count > 1 ? " x" + count : "") + "]";
	}

	private static int count(Map<String, String> backend) {
		try {
			return Math.max(1, Integer.parseInt(backend.getOrDefault("share.item.count", "1").trim()));
		} catch (NumberFormatException exception) {
			return 1;
		}
	}

	private static Match containerMatch(ChatShareConfig.ContainerShare config, Player sender, String rawId, int length) {
		String id = snapshotId(rawId);

		if (id == null) {
			return null;
		}

		TagResolver name = Placeholder.unparsed("player_name", sender.getUsername());
		Component fragment = MM.deserialize(tags(config.format()), name).clickEvent(ClickEvent.runCommand("/" + VIEW_COMMAND + " " + id));

		if (!config.hover().isBlank()) {
			fragment = fragment.hoverEvent(HoverEvent.showText(MM.deserialize(tags(config.hover()), name)));
		}

		return new Match(length, fragment, PLAIN.serialize(fragment));
	}

	private static Component textFragment(ChatShareConfig.TextShare share, Player sender, Map<String, String> backend, UnaryOperator<String> legacyToMini) {
		for (String format : share.formats()) {
			String filled = fill(format, sender, backend, legacyToMini);

			if (filled == null) {
				continue;
			}

			Component fragment = MM.deserialize(filled);
			String hover = share.hover().isBlank() ? null : fill(share.hover(), sender, backend, legacyToMini);

			if (hover != null) {
				fragment = fragment.hoverEvent(HoverEvent.showText(MM.deserialize(hover)));
			}

			String clickValue = share.clickValue().isBlank() ? null : fill(share.clickValue(), sender, backend, null);
			ClickEvent click = clickValue == null ? null : click(share.clickAction(), clickValue);

			return click == null ? fragment : fragment.clickEvent(click);
		}

		return null;
	}

	/**
	 * The hover card and click around a sender's name, as a wrapper around the
	 * display string the formats already use.
	 *
	 * The display is spliced into a serialized wrapper rather than parsed: it can
	 * hold tags only the backends resolve, and a round trip through a parser that
	 * does not know them would escape them into visible text.
	 */
	public static String wrapPlayerName(ChatShareConfig config, Player sender, String display, Map<String, String> backendValues, UnaryOperator<String> legacyToMini) {
		if (config == null || !config.enabled() || !config.playerName().enabled() || sender == null || display == null || display.isBlank()) {
			return display;
		}

		try {
			Map<String, String> backend = backendValues == null ? Map.of() : backendValues;
			List<Component> lines = new ArrayList<>();

			for (String line : config.playerName().hover()) {
				String filled = fill(line, sender, backend, legacyToMini);

				if (filled != null) {
					lines.add(MM.deserialize(filled));
				}
			}

			Component slot = Component.text(NAME_SLOT);

			if (!lines.isEmpty()) {
				slot = slot.hoverEvent(HoverEvent.showText(Component.join(JoinConfiguration.newlines(), lines)));
			}

			String clickValue = config.playerName().clickValue().isBlank() ? null : fill(config.playerName().clickValue(), sender, backend, null);
			ClickEvent click = clickValue == null ? null : click(config.playerName().clickAction(), clickValue);

			if (click != null) {
				slot = slot.clickEvent(click);
			}

			String wrapper = MM.serialize(slot);

			return wrapper.contains(NAME_SLOT) ? wrapper.replace(NAME_SLOT, display) : display;
		} catch (RuntimeException exception) {
			return display;
		}
	}

	/**
	 * What every backend needs to know: which keywords make it capture something,
	 * and which tokens to resolve when a keyword (or any message, for the name
	 * card) calls for them.
	 */
	public static String syncJson(ChatShareConfig config) {
		JsonObject root = new JsonObject();
		JsonArray always = new JsonArray();
		JsonArray definitions = new JsonArray();

		root.addProperty("v", 1);

		if (config != null && config.enabled()) {
			if (config.playerName().enabled()) {
				Set<String> keys = new LinkedHashSet<>();

				for (String line : config.playerName().hover()) {
					collectTokens(line, keys);
				}

				collectTokens(config.playerName().clickValue(), keys);
				keys.forEach(always::add);
			}

			if (config.item().enabled()) {
				definitions.add(definition("item", config.item().keywords(), Set.of()));
			}

			if (config.inventory().enabled()) {
				definitions.add(definition("inv", config.inventory().keywords(), Set.of()));
			}

			if (config.enderChest().enabled()) {
				definitions.add(definition("ender", config.enderChest().keywords(), Set.of()));
			}

			for (ChatShareConfig.TextShare share : config.placeholders()) {
				Set<String> keys = new LinkedHashSet<>();

				share.formats().forEach(format -> collectTokens(format, keys));
				collectTokens(share.hover(), keys);
				collectTokens(share.clickValue(), keys);

				if (!keys.isEmpty()) {
					definitions.add(definition("text", share.keywords(), keys));
				}
			}
		}

		root.add("always", always);
		root.add("defs", definitions);

		return root.toString();
	}

	private static JsonObject definition(String type, List<String> keywords, Set<String> keys) {
		JsonObject definition = new JsonObject();
		JsonArray keywordArray = new JsonArray();
		JsonArray keyArray = new JsonArray();

		keywords.forEach(keywordArray::add);
		keys.forEach(keyArray::add);
		definition.addProperty("t", type);
		definition.add("k", keywordArray);
		definition.add("p", keyArray);

		return definition;
	}

	private static void collectTokens(String template, Set<String> keys) {
		if (template == null || template.isBlank()) {
			return;
		}

		Matcher matcher = TOKEN.matcher(template);

		while (matcher.find()) {
			if (!BUILT_IN.contains(matcher.group(1))) {
				keys.add(matcher.group(1));
			}
		}
	}

	/**
	 * Fill a template's tokens, or answer null when one has no value: a format is
	 * all or nothing, which is what lets a list of them fall through to the first
	 * one this server can actually answer.
	 *
	 * @param legacyToMini how a backend value becomes MiniMessage; null when the
	 *                     result is not markup (a command to suggest), and the
	 *                     value's colour codes are dropped instead
	 */
	private static String fill(String template, Player sender, Map<String, String> backend, UnaryOperator<String> legacyToMini) {
		Matcher matcher = TOKEN.matcher(template);
		StringBuilder output = new StringBuilder();

		while (matcher.find()) {
			String key = matcher.group(1);
			String value = builtIn(key, sender, legacyToMini != null);

			if (value == null) {
				String raw = backend.get(key);

				if (raw == null || raw.isBlank()) {
					return null;
				}

				String legacy = raw.replace('\u00a7', '&');
				value = legacyToMini == null ? legacy.replaceAll("&(#[0-9a-fA-F]{6}|[0-9a-fk-orxA-FK-ORX])", "") : legacyToMini.apply(legacy);
			}

			matcher.appendReplacement(output, Matcher.quoteReplacement(value));
		}

		matcher.appendTail(output);

		return output.toString();
	}

	private static String builtIn(String key, Player sender, boolean markup) {
		return switch (key) {
			case "player_name", "sender_name" -> sender.getUsername();
			case "server_name" -> sender.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("");
			case "ping" -> Long.toString(Math.max(0L, sender.getPing()));
			case "ping_colored" -> {
				long ping = Math.max(0L, sender.getPing());
				String color = ping < 50 ? "green" : ping < 100 ? "yellow" : "red";

				yield markup ? "<" + color + ">" + ping + "</" + color + ">" : Long.toString(ping);
			}
			default -> null;
		};
	}

	/** {@code %name%} for the handful of names a format may use becomes a MiniMessage tag. */
	private static String tags(String format) {
		return format
			.replace("%command%", "<command>")
			.replace("%item%", "<item>")
			.replace("%amount%", "<amount>")
			.replace("%player_name%", "<player_name>");
	}

	private static ClickEvent click(String action, String value) {
		if (action == null || value == null || value.isBlank()) {
			return null;
		}

		return switch (action.trim().toLowerCase(Locale.ROOT)) {
			case "suggest_command" -> ClickEvent.suggestCommand(value);
			case "run_command" -> ClickEvent.runCommand(value);
			case "open_url" -> ClickEvent.openUrl(value);
			case "copy_to_clipboard" -> ClickEvent.copyToClipboard(value);
			default -> null;
		};
	}

	private static String snapshotId(String raw) {
		return raw != null && SNAPSHOT_ID.matcher(raw).matches() ? raw : null;
	}

	private static Component component(String json) {
		if (json == null || json.isBlank()) {
			return null;
		}

		try {
			return GSON.deserialize(json);
		} catch (RuntimeException exception) {
			return null;
		}
	}

	private static Component tooltip(String json) {
		if (json == null || json.isBlank()) {
			return null;
		}

		try {
			List<Component> lines = new ArrayList<>();

			for (JsonElement element : JsonParser.parseString(json).getAsJsonArray()) {
				if (lines.size() >= MAX_TOOLTIP_LINES) {
					break;
				}

				lines.add(GSON.deserializeFromTree(element));
			}

			return lines.isEmpty() ? null : Component.join(JoinConfiguration.newlines(), lines);
		} catch (RuntimeException exception) {
			return null;
		}
	}
}
