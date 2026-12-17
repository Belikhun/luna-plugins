package dev.belikhun.luna.modsync.forge.server;

import dev.belikhun.luna.modsync.api.client.Hello;
import dev.belikhun.luna.modsync.forge.HelloCodec;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

/**
 * What the gate tells players. A disconnect screen cannot hold a link anybody can
 * click, so the page address is short and printed in full; chat lines get the click.
 */
final class GateMessages {
	private GateMessages() {
	}

	/** Refusal for a client that has no luna-modsync at all. */
	static Component missingMod(Hello hello) {
		String page = shortPage(hello);

		return title(hello)
			.append(line("Máy chủ này cần mod Luna Modsync để modpack của bạn luôn khớp với máy chủ.", ChatFormatting.WHITE))
			.append(Component.literal("\n\n"))
			.append(line("1. Tải mod tại ", ChatFormatting.GRAY))
			.append(Component.literal(page).withStyle(ChatFormatting.AQUA, ChatFormatting.UNDERLINE))
			.append(Component.literal("\n"))
			.append(line("2. Bỏ tệp vừa tải vào thư mục mods của modpack", ChatFormatting.GRAY))
			.append(Component.literal("\n"))
			.append(line("3. Mở lại trò chơi rồi vào lại máy chủ", ChatFormatting.GRAY));
	}

	/**
	 * Refusal for a client that has the mod but not the server's release. The mod reads
	 * the hello and starts the update itself; the text is for when it cannot.
	 */
	static Component behind(Hello hello, int theirs) {
		MutableComponent message = title(hello)
			.append(line(theirs > 0
				? "Modpack của bạn đang ở bản " + theirs + ", máy chủ đã có bản " + hello.version() + "."
				: "Máy chủ dùng modpack " + hello.name() + " bản " + hello.version() + ".", ChatFormatting.WHITE))
			.append(Component.literal("\n\n"))
			.append(line("Luna Modsync sẽ tự tải bản cập nhật. Nếu không thấy gì, hãy xem ", ChatFormatting.GRAY))
			.append(Component.literal(shortPage(hello)).withStyle(ChatFormatting.AQUA, ChatFormatting.UNDERLINE));

		return carrying(message, hello);
	}

	/** Refusal for a client whose game directory belongs to another pack. */
	static Component foreign(Hello hello, String theirs) {
		MutableComponent message = title(hello)
			.append(line("Thư mục trò chơi này đang dùng modpack " + theirs + ".", ChatFormatting.WHITE))
			.append(Component.literal("\n\n"))
			.append(line("Hãy cài modpack " + hello.name() + " vào một hồ sơ riêng trong launcher. Hướng dẫn: ", ChatFormatting.GRAY))
			.append(Component.literal(shortPage(hello)).withStyle(ChatFormatting.AQUA, ChatFormatting.UNDERLINE));

		return carrying(message, hello);
	}

	/** Chat line in warn mode for a client without the mod. */
	static Component warnMissingMod(Hello hello) {
		return prefix()
			.append(line("Máy chủ sắp yêu cầu mod Luna Modsync để modpack luôn khớp. Tải tại ", ChatFormatting.YELLOW))
			.append(link(hello));
	}

	/** Chat line in warn mode for a client behind; the mod offers the update when it sees it. */
	static Component warnBehind(Hello hello, int theirs) {
		MutableComponent message = prefix()
			.append(line(theirs > 0
				? "Modpack của bạn đang ở bản " + theirs + ", máy chủ đã có bản " + hello.version() + ". "
				: "Máy chủ dùng modpack " + hello.name() + " bản " + hello.version() + ". ", ChatFormatting.YELLOW))
			.append(line("Xem thêm tại ", ChatFormatting.GRAY))
			.append(link(hello));

		return carrying(message, hello);
	}

	private static MutableComponent carrying(MutableComponent message, Hello hello) {
		return Component.empty()
			.withStyle(Style.EMPTY.withInsertion(HelloCodec.encode(hello)))
			.append(message);
	}

	private static MutableComponent title(Hello hello) {
		return Component.literal(hello.name())
			.withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
			.append(Component.literal("\n\n").withStyle(Style.EMPTY));
	}

	private static MutableComponent prefix() {
		return Component.literal("[Luna Modsync] ").withStyle(ChatFormatting.GOLD);
	}

	private static MutableComponent line(String text, ChatFormatting color) {
		return Component.literal(text).withStyle(Style.EMPTY.withColor(color));
	}

	private static MutableComponent link(Hello hello) {
		return Component.literal(shortPage(hello)).withStyle(Style.EMPTY
			.withColor(ChatFormatting.AQUA)
			.withUnderlined(true)
			.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, hello.page())));
	}

	private static String shortPage(Hello hello) {
		String page = hello.page() == null
			? hello.base()
			: hello.page();

		return page.replaceFirst("^https?://", "");
	}
}
