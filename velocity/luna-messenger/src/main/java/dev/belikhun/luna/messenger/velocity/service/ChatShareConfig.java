package dev.belikhun.luna.messenger.velocity.service;

import dev.belikhun.luna.core.api.config.ConfigValues;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The {@code share:} section: what a player can drop into a chat line to show
 * something of theirs, and how each one is drawn.
 *
 * Three kinds are built in because only a backend can produce them (the held
 * item, the inventory, the ender chest), one because only the text can
 * ({@code [/command]}), and the rest are operator-defined text placeholders: a
 * list of keywords and a MiniMessage format whose {@code %tokens%} the sender's
 * backend resolves. Everything here is read again by {@code /lunamessenger
 * reload}, and the proxy tells the backends which tokens it now needs, so a new
 * placeholder needs no restart anywhere.
 *
 * The defaults are the formats InteractiveChat had on survival, so a config
 * with no {@code share:} section behaves the way players already know.
 */
public record ChatShareConfig(
	boolean enabled,
	int maxPerMessage,
	CommandShare command,
	ItemShare item,
	ContainerShare inventory,
	ContainerShare enderChest,
	List<TextShare> placeholders,
	PlayerName playerName
) {
	public record CommandShare(boolean enabled, String format, String hover, String action) {
	}

	public record ItemShare(boolean enabled, List<String> keywords, String format, String singularFormat, String emptyMessage) {
	}

	public record ContainerShare(boolean enabled, List<String> keywords, String format, String hover) {
	}

	/**
	 * @param formats tried in order; the first one whose tokens all resolve on the
	 *                sender's server is used, so a format built on a plugin only
	 *                survival has can be followed by a plainer one for everywhere else
	 */
	public record TextShare(String id, List<String> keywords, List<String> formats, String hover, String clickAction, String clickValue, String description) {
	}

	/** The hover card and click on a sender's name; a hover line with an unresolved token is dropped. */
	public record PlayerName(boolean enabled, List<String> hover, String clickAction, String clickValue) {
	}

	public static ChatShareConfig parse(Map<String, Object> root) {
		ChatShareConfig defaults = defaults();

		if (root == null || root.isEmpty()) {
			return defaults;
		}

		Map<String, Object> command = ConfigValues.map(root.get("command"));
		Map<String, Object> item = ConfigValues.map(root.get("item"));
		Map<String, Object> inventory = ConfigValues.map(root.get("inventory"));
		Map<String, Object> ender = ConfigValues.map(root.get("ender-chest"));
		Map<String, Object> playerName = ConfigValues.map(root.get("player-name"));

		List<TextShare> placeholders = defaults.placeholders();

		if (root.containsKey("placeholders")) {
			placeholders = new ArrayList<>();

			for (Map.Entry<String, Object> entry : ConfigValues.map(root.get("placeholders")).entrySet()) {
				Map<String, Object> section = ConfigValues.map(entry.getValue());
				List<String> keywords = keywords(section.get("keywords"), List.of());
				List<String> formats = textList(section.get("format"));

				if (keywords.isEmpty() || formats.isEmpty() || !ConfigValues.booleanValue(section.get("enabled"), true)) {
					continue;
				}

				placeholders.add(new TextShare(
					entry.getKey(),
					keywords,
					formats,
					ConfigValues.stringPreserveWhitespace(section.get("hover"), ""),
					ConfigValues.string(section.get("click-action"), ""),
					ConfigValues.stringPreserveWhitespace(section.get("click-value"), ""),
					ConfigValues.string(section.get("description"), "")
				));
			}
		}

		return new ChatShareConfig(
			ConfigValues.booleanValue(root.get("enabled"), true),
			Math.max(1, ConfigValues.integerValue(root.get("max-per-message"), defaults.maxPerMessage())),
			new CommandShare(
				ConfigValues.booleanValue(command.get("enabled"), true),
				ConfigValues.string(command.get("format"), defaults.command().format()),
				ConfigValues.string(command.get("hover"), defaults.command().hover()),
				ConfigValues.string(command.get("action"), defaults.command().action())
			),
			new ItemShare(
				ConfigValues.booleanValue(item.get("enabled"), true),
				keywords(item.get("keywords"), defaults.item().keywords()),
				ConfigValues.string(item.get("format"), defaults.item().format()),
				ConfigValues.string(item.get("singular-format"), defaults.item().singularFormat()),
				ConfigValues.string(item.get("empty-message"), defaults.item().emptyMessage())
			),
			container(inventory, defaults.inventory()),
			container(ender, defaults.enderChest()),
			List.copyOf(placeholders),
			new PlayerName(
				ConfigValues.booleanValue(playerName.get("enabled"), defaults.playerName().enabled()),
				playerName.containsKey("hover") ? textList(playerName.get("hover")) : defaults.playerName().hover(),
				ConfigValues.string(playerName.get("click-action"), defaults.playerName().clickAction()),
				ConfigValues.stringPreserveWhitespace(playerName.get("click-value"), defaults.playerName().clickValue())
			)
		);
	}

	public static ChatShareConfig defaults() {
		String position = "<white>@<#96ffbf>%player_world%</#96ffbf> <#8bff47>%biome%</#8bff47> <gray>(X <green>%player_x%</green> <white><bold>/</bold></white> Y <aqua>%player_y%</aqua> <white><bold>/</bold></white> Z <yellow>%player_z%</yellow>)</gray></white>";

		return new ChatShareConfig(
			true,
			8,
			new CommandShare(true, "<#9c8cff>[<#d1c9ff>%command%</#d1c9ff>]</#9c8cff>", "<yellow>Nhấn để thực thi câu lệnh này</yellow>", "suggest_command"),
			new ItemShare(
				true,
				List.of("[item]", "[i]"),
				"<#30c1ff>[<#5cceff>%item%</#5cceff> <gray>x%amount%</gray>]</#30c1ff>",
				"<#30c1ff>[<#5cceff>%item%</#5cceff>]</#30c1ff>",
				"<red>Bạn không có gì để hiện cả! Thử cầm gì đó trên tay của bạn!</red>"
			),
			new ContainerShare(true, List.of("[inv]", "[inventory]"), "<aqua><bold>[</bold>Túi đồ của <bold>%player_name%]</bold></aqua>", "<aqua>Nhấn để xem!</aqua>"),
			new ContainerShare(true, List.of("[ender]", "[e]"), "<light_purple><bold>[</bold>Rương Ender của <bold>%player_name%]</bold></light_purple>", "<aqua>Nhấn để xem!</aqua>"),
			List.of(
				new TextShare("pos", List.of("[pos]", "[p]", "[loc]"), List.of(position.replace("%biome%", "%rs_biome%"), position.replace("%biome%", "%player_biome%")), "", "", "", "Chia sẻ vị trí hiện tại của bạn!"),
				new TextShare("ping", List.of("[ping]"), List.of("%ping_colored%ms"), "", "", "", "Chia sẻ ping hiện tại của bạn!"),
				new TextShare("adv", List.of("[adv]", "[acv]"), List.of("<#94ffbb>%Advancements_completedAmount%</#94ffbb><gray>/</gray><#dfbfff>%math_{Advancements_completedAmount} + {Advancements_remainingAmount}%</#dfbfff> <white>thành tựu</white> <gray>(còn %Advancements_remainingAmount%)</gray>"), "", "", "", "Chia sẻ tiến trình hoàn thành game của bạn!"),
				new TextShare("xp", List.of("[xp]", "[l]", "[lvl]", "[level]"), List.of(
					"<#ffbfcc>Lv.%player_level%</#ffbfcc> <#e2ffc9>%player_current_exp%XP</#e2ffc9> %progress_bar_{player_exp}_l:18_c:#c9f1ff░_r:#8a8a8a░_p:#c9f1ff░_m:1%",
					"<#ffbfcc>Lv.%player_level%</#ffbfcc>"
				), "", "", "", "Chia sẻ thông tin kinh nghiệm của bạn!"),
				new TextShare("bal", List.of("[bal]", "[money]", "[m]"), List.of("<#FFDFD4><bold>%vault_eco_balance%</bold></#FFDFD4> <#FCF0A0>⛃</#FCF0A0>"), "Số dư hiện tại của %player_name%", "", "", "Chia sẻ số xu của bạn!")
			),
			new PlayerName(
				true,
				List.of(
					"<white>Thế Giới <#96ffbf>%player_world%</#96ffbf> <gray>(X <green>%player_x%</green> <white><bold>/</bold></white> Y <aqua>%player_y%</aqua> <white><bold>/</bold></white> Z <yellow>%player_z%</yellow>)</gray></white>",
					"<white>Quần Xã: <gold>%player_biome_capitalized%</gold></white>",
					"<white>Máu: <red>%player_health_rounded%</red><gray>/%player_max_health_rounded%</gray></white>",
					"<white>Ping: %ping_colored%ms</white>"
				),
				"suggest_command",
				"/msg %player_name% "
			)
		);
	}

	private static ContainerShare container(Map<String, Object> section, ContainerShare fallback) {
		return new ContainerShare(
			ConfigValues.booleanValue(section.get("enabled"), true),
			keywords(section.get("keywords"), fallback.keywords()),
			ConfigValues.string(section.get("format"), fallback.format()),
			ConfigValues.string(section.get("hover"), fallback.hover())
		);
	}

	private static List<String> keywords(Object value, List<String> fallback) {
		List<String> output = new ArrayList<>();

		for (String keyword : textList(value)) {
			String normalized = keyword.trim().toLowerCase(Locale.ROOT);

			// a keyword is matched as written, and one without brackets would fire
			// in the middle of ordinary words
			if (normalized.length() >= 3 && normalized.startsWith("[") && normalized.endsWith("]")) {
				output.add(normalized);
			}
		}

		return output.isEmpty() ? fallback : List.copyOf(output);
	}

	/** A scalar or a list, as a list: {@code format:} takes either. */
	private static List<String> textList(Object value) {
		List<String> output = new ArrayList<>();

		if (value instanceof Iterable<?> iterable) {
			for (Object item : iterable) {
				if (item != null && !String.valueOf(item).isBlank()) {
					output.add(String.valueOf(item));
				}
			}
		} else if (value != null && !String.valueOf(value).isBlank()) {
			output.add(String.valueOf(value));
		}

		return List.copyOf(output);
	}
}
