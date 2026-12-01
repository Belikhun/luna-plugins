package dev.belikhun.luna.music.mc.compat;

import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;

/**
 * MiniMessage into a game component, click and hover events and fonts included.
 *
 * luna-core's own converter leaves those two out on purpose: their classes
 * changed shape inside the range it supports, and the text it renders (menu
 * titles, item names) never needs them. Chat lines with buttons do, so this is
 * the same walk over the Adventure tree with the events carried across, kept
 * in the compat set so each game line can build them its own way.
 */
public final class MusicText {
	private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

	private MusicText() {
	}

	public static Component mini(String miniMessage) {
		if (miniMessage == null || miniMessage.isBlank()) {
			return Component.empty();
		}

		return convert(MINI_MESSAGE.deserialize("<!italic>" + miniMessage));
	}

	private static MutableComponent convert(net.kyori.adventure.text.Component source) {
		MutableComponent converted;

		if (source instanceof TextComponent text) {
			converted = Component.literal(text.content());
		} else if (source instanceof TranslatableComponent translatable) {
			converted = Component.translatable(translatable.key());
		} else {
			converted = Component.empty();
		}

		converted.setStyle(style(source.style()));

		for (net.kyori.adventure.text.Component child : source.children()) {
			converted.append(convert(child));
		}

		return converted;
	}

	private static Style style(net.kyori.adventure.text.format.Style source) {
		Style style = Style.EMPTY;

		if (source.color() != null) {
			style = style.withColor(TextColor.fromRgb(source.color().value()));
		}

		// the lyric highlight draws from its own font (luna:lyric_fx); dropping it
		// sends the pill's code points in the default font, where they take width
		if (source.font() != null) {
			style = style.withFont(new ResourceLocation(source.font().namespace(), source.font().value()));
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

		net.kyori.adventure.text.event.ClickEvent click = source.clickEvent();

		if (click != null) {
			ClickEvent.Action action = switch (click.action()) {
				case RUN_COMMAND -> ClickEvent.Action.RUN_COMMAND;
				case SUGGEST_COMMAND -> ClickEvent.Action.SUGGEST_COMMAND;
				case OPEN_URL -> ClickEvent.Action.OPEN_URL;
				case COPY_TO_CLIPBOARD -> ClickEvent.Action.COPY_TO_CLIPBOARD;
				default -> null;
			};

			if (action != null) {
				style = style.withClickEvent(new ClickEvent(action, click.value()));
			}
		}

		net.kyori.adventure.text.event.HoverEvent<?> hover = source.hoverEvent();

		if (hover != null && hover.value() instanceof net.kyori.adventure.text.Component shown) {
			style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, convert(shown)));
		}

		return style;
	}
}
