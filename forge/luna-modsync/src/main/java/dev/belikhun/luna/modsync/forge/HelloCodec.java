package dev.belikhun.luna.modsync.forge;

import dev.belikhun.luna.modsync.api.client.Hello;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

/**
 * Carries a server's {@link Hello} inside a chat component, as the component's
 * {@code insertion} (the text shift-click would type). Nothing renders it, every
 * proxy and serializer passes it through, and it survives being nested inside a
 * proxy's own "cannot connect" message, so the same disconnect reason reads as
 * plain instructions to a player without the mod and as a release to one with it.
 */
public final class HelloCodec {
	private static final String PREFIX = "lunamodsync-hello:";
	private static final int MAX_DEPTH = 16;

	private HelloCodec() {
	}

	/**
	 * Encodes a hello for an insertion.
	 *
	 * @param hello the hello
	 * @return the insertion text
	 */
	public static String encode(Hello hello) {
		byte[] json = ModsyncJson.gson().toJson(hello).getBytes(StandardCharsets.UTF_8);

		return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(json);
	}

	/**
	 * Finds a hello anywhere in a component tree.
	 *
	 * @param component a disconnect reason or a chat line
	 * @return the hello, if one is there and well formed
	 */
	public static Optional<Hello> find(Component component) {
		return find(component, 0);
	}

	private static Optional<Hello> find(Component component, int depth) {
		if (component == null || depth > MAX_DEPTH) {
			return Optional.empty();
		}

		String insertion = component.getStyle().getInsertion();

		if (insertion != null && insertion.startsWith(PREFIX)) {
			Optional<Hello> hello = decode(insertion.substring(PREFIX.length()));

			if (hello.isPresent()) {
				return hello;
			}
		}

		if (component.getContents() instanceof TranslatableContents translatable) {
			for (Object argument : translatable.getArgs()) {
				if (argument instanceof Component nested) {
					Optional<Hello> hello = find(nested, depth + 1);

					if (hello.isPresent()) {
						return hello;
					}
				}
			}
		}

		for (Component sibling : component.getSiblings()) {
			Optional<Hello> hello = find(sibling, depth + 1);

			if (hello.isPresent()) {
				return hello;
			}
		}

		return Optional.empty();
	}

	private static Optional<Hello> decode(String text) {
		try {
			String json = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
			Hello hello = ModsyncJson.gson().fromJson(json, Hello.class);

			if (hello == null || !ModsyncJson.isPackId(hello.pack()) || hello.publicKey() == null || hello.version() < 1) {
				return Optional.empty();
			}

			URI base = URI.create(hello.base());

			if (base.getHost() == null || !("https".equals(base.getScheme()) || "http".equals(base.getScheme()))) {
				return Optional.empty();
			}

			return Optional.of(hello);
		} catch (RuntimeException e) {
			return Optional.empty();
		}
	}
}
