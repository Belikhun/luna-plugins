package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.api.config.ConfigValues;
import dev.belikhun.luna.core.api.config.YamlConfigFile;
import dev.belikhun.luna.core.api.string.MiniText;
import dev.belikhun.luna.core.mc.text.LunaTextComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * messages.yml, rendered.
 *
 * Every placeholder value is escaped before it lands in the MiniMessage, because
 * most of them are someone else's words: a video title is whatever its uploader
 * typed, and a title holding {@code <click:...>} must not become a button. The
 * one exception is {@link Args#raw}, for values luna builds itself (a URL
 * inside a click action), which are sanitised instead.
 */
public final class MusicMessages {
	private final YamlConfigFile file;

	public MusicMessages(YamlConfigFile file) {
		this.file = file;
	}

	/** Placeholder values for one message. */
	public static final class Args {
		private final Map<String, String> values = new LinkedHashMap<>();

		public static Args of() {
			return new Args();
		}

		public static Args of(String key, Object value) {
			return new Args().text(key, value);
		}

		/** A value shown as text; MiniMessage tags in it are escaped. */
		public Args text(String key, Object value) {
			values.put(key, MiniText.escape(value == null ? "" : String.valueOf(value)));
			return this;
		}

		/** A value already in MiniMessage, e.g. another rendered message line. */
		public Args mini(String key, String value) {
			values.put(key, value == null ? "" : value);
			return this;
		}

		/**
		 * A value placed inside a quoted tag argument, such as a click command.
		 * Quotes and tag brackets are stripped, since no URL or file name luna
		 * hands out needs them and either would end the argument early.
		 */
		public Args raw(String key, Object value) {
			String text = value == null ? "" : String.valueOf(value);
			values.put(key, text.replace("'", "").replace("\"", "").replace("<", "").replace(">", "").replace("\\", ""));
			return this;
		}

		String apply(String template) {
			String result = template;

			for (Map.Entry<String, String> entry : values.entrySet()) {
				result = result.replace("{" + entry.getKey() + "}", entry.getValue());
			}

			return result;
		}
	}

	/** The template under a key, placeholders filled; the key itself when it is missing, so a gap shows. */
	public String mini(String key, Args args) {
		// not getString: that trims, and a template's edge spaces are layout
		// (the prefix's trailing space is what separates the icon from the line)
		String template = ConfigValues.stringPreserveWhitespace(file.get(key), key);
		return args == null ? template : args.apply(template);
	}

	public List<String> miniLines(String key, Args args) {
		List<String> lines = new ArrayList<>();

		for (String line : file.getStringList(key)) {
			lines.add(args == null ? line : args.apply(line));
		}

		return lines;
	}

	/** A chat line: prefix plus the message. */
	public Component chat(String key, Args args) {
		return LunaTextComponents.mini(mini("prefix", null) + mini(key, args));
	}

	/** A message without the chat prefix: boss bars, menu titles. */
	public Component plain(String key, Args args) {
		return LunaTextComponents.mini(mini(key, args));
	}

	/** Render a MiniMessage string already built from templates. */
	public Component render(String mini) {
		return LunaTextComponents.mini(mini);
	}
}
