package dev.belikhun.luna.modsync.api.format;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import dev.belikhun.luna.modsync.api.crypto.Hashes;
import dev.belikhun.luna.modsync.api.paths.PackPaths;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads and writes the modsync documents. Every read validates, so code past this
 * point never sees a malformed path, hash or id.
 */
public final class ModsyncJson {
	/** The format version this build writes and reads. */
	public static final int FORMAT = 1;

	/** The loaders a pack may name. */
	public static final Set<String> LOADERS = Set.of("neoforge", "forge", "fabric");

	private static final Pattern PACK_ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private ModsyncJson() {
	}

	/**
	 * Serialises any modsync document.
	 *
	 * @param document a record from this package
	 * @return UTF-8 JSON, the exact bytes to sign and publish
	 */
	public static byte[] write(Object document) {
		return (GSON.toJson(document) + "\n").getBytes(StandardCharsets.UTF_8);
	}

	/**
	 * Reads and validates a manifest.
	 *
	 * @param data UTF-8 JSON
	 * @return the manifest
	 * @throws FormatException naming what is wrong
	 */
	public static PackManifest readManifest(byte[] data) {
		PackManifest manifest = parse(data, PackManifest.class);

		checkFormat(manifest.format());
		checkPack(manifest.pack());
		checkLoader(manifest.loader());

		if (manifest.version() < 1) {
			throw new FormatException("manifest version must be 1 or more");
		}

		Set<String> seen = new HashSet<>();

		for (ManifestFile file : manifest.fileList()) {
			PackPaths.validate(file.path());

			// Windows and macOS do not tell Mods/A.jar from mods/a.jar
			if (!seen.add(file.path().toLowerCase(Locale.ROOT))) {
				throw new FormatException("path listed twice: " + file.path());
			}

			checkHash(file.sha512(), file.path());
			file.filePolicy();

			if (file.size() < 0) {
				throw new FormatException("negative size: " + file.path());
			}

			if (file.sources().isEmpty()) {
				throw new FormatException("no download source: " + file.path());
			}

			for (String url : file.sources()) {
				checkUrl(url);
			}

			for (String hash : file.previousHashes()) {
				checkHash(hash, file.path());
			}
		}

		for (RetiredPath retired : manifest.retiredList()) {
			PackPaths.validate(retired.path());

			for (String hash : retired.hashes()) {
				checkHash(hash, retired.path());
			}
		}

		checkOptions(manifest.optionMap());

		return manifest;
	}

	/**
	 * Reads and validates a channel.
	 *
	 * @param data UTF-8 JSON
	 * @return the channel
	 * @throws FormatException naming what is wrong
	 */
	public static PackChannel readChannel(byte[] data) {
		PackChannel channel = parse(data, PackChannel.class);

		checkFormat(channel.format());
		checkPack(channel.pack());
		checkLoader(channel.loader());

		if (channel.latest() < 1) {
			throw new FormatException("channel names no release");
		}

		return channel;
	}

	/**
	 * Reads and validates a patch.
	 *
	 * @param data UTF-8 JSON
	 * @return the patch
	 * @throws FormatException naming what is wrong
	 */
	public static PackPatch readPatch(byte[] data) {
		PackPatch patch = parse(data, PackPatch.class);

		checkFormat(patch.format());
		checkPack(patch.pack());

		if (patch.to() != patch.from() + 1 && patch.from() != 0) {
			throw new FormatException("a patch spans one release");
		}

		return patch;
	}

	/**
	 * Reads a client's state file.
	 *
	 * @param data UTF-8 JSON
	 * @return the state
	 * @throws FormatException naming what is wrong
	 */
	public static ClientState readState(byte[] data) {
		ClientState state = parse(data, ClientState.class);

		checkFormat(state.format());
		checkPack(state.pack());

		if (state.publicKey() == null || state.publicKey().isBlank()) {
			throw new FormatException("state pins no key");
		}

		checkUrl(state.base());

		return state;
	}

	/**
	 * Whether a string is a valid pack id: lower-case letters, digits and dashes.
	 *
	 * @param id the id
	 * @return true when valid
	 */
	public static boolean isPackId(String id) {
		return id != null && PACK_ID.matcher(id).matches();
	}

	/**
	 * The shared Gson, for documents outside this package (pack definitions).
	 *
	 * @return the instance
	 */
	public static Gson gson() {
		return GSON;
	}

	private static <T> T parse(byte[] data, Class<T> type) {
		T value;

		try {
			value = GSON.fromJson(new String(data, StandardCharsets.UTF_8), type);
		} catch (JsonParseException e) {
			throw new FormatException("not valid JSON: " + e.getMessage());
		}

		if (value == null) {
			throw new FormatException("empty document");
		}

		return value;
	}

	private static void checkFormat(int format) {
		if (format != FORMAT) {
			throw new FormatException("format " + format + " is not one this build reads (" + FORMAT + ")");
		}
	}

	private static void checkPack(String pack) {
		if (!isPackId(pack)) {
			throw new FormatException("bad pack id: " + pack);
		}
	}

	private static void checkLoader(String loader) {
		if (loader == null || !LOADERS.contains(loader)) {
			throw new FormatException("unknown loader: " + loader);
		}
	}

	private static void checkHash(String hash, String path) {
		if (!Hashes.isSha512(hash)) {
			throw new FormatException("bad sha512 for " + path);
		}
	}

	private static void checkUrl(String url) {
		try {
			URI uri = new URI(url);
			String scheme = uri.getScheme();

			if (uri.getHost() == null || scheme == null || !(scheme.equals("https") || scheme.equals("http"))) {
				throw new FormatException("not an http(s) URL: " + url);
			}
		} catch (URISyntaxException | NullPointerException e) {
			throw new FormatException("not a URL: " + url);
		}
	}

	private static void checkOptions(Map<String, String> options) {
		for (Map.Entry<String, String> entry : options.entrySet()) {
			String key = entry.getKey();
			String value = entry.getValue();

			if (key.isEmpty() || key.indexOf(':') >= 0 || key.indexOf('\n') >= 0 || key.indexOf('\r') >= 0) {
				throw new FormatException("bad option key: " + key);
			}

			if (value == null || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
				throw new FormatException("bad value for option " + key);
			}
		}
	}
}
