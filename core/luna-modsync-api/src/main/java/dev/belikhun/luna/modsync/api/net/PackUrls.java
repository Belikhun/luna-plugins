package dev.belikhun.luna.modsync.api.net;

/**
 * Where a pack's documents live on the file host. One layout, shared by the server
 * that publishes and the client that reads.
 *
 * <pre>
 * /packs/&lt;pack&gt;/channel.json                  the latest release
 * /packs/&lt;pack&gt;/versions/&lt;n&gt;/manifest.json    a release's whole state
 * /packs/&lt;pack&gt;/patches/&lt;n&gt;.json             what release n changed
 * /blobs/sha512/&lt;hash&gt;                         file content, immutable
 * /&lt;pack&gt;                                      the install page players are sent to
 * </pre>
 *
 * Every document has its Ed25519 signature beside it as {@code <url>.sig}.
 */
public final class PackUrls {
	/** Where Modrinth serves files from: the one origin a release links besides its own host. */
	public static final String MODRINTH_CDN = "https://cdn.modrinth.com";

	private PackUrls() {
	}

	/**
	 * @param base host root, e.g. {@code https://dl.mc.belikhun.dev}
	 * @param pack pack id
	 * @return the channel URL
	 */
	public static String channel(String base, String pack) {
		return trim(base) + "/packs/" + pack + "/channel.json";
	}

	/**
	 * @param base    host root
	 * @param pack    pack id
	 * @param version release number
	 * @return the manifest URL
	 */
	public static String manifest(String base, String pack, int version) {
		return trim(base) + "/packs/" + pack + "/versions/" + version + "/manifest.json";
	}

	/**
	 * @param base    host root
	 * @param pack    pack id
	 * @param version release number the patch leads to
	 * @return the patch URL
	 */
	public static String patch(String base, String pack, int version) {
		return trim(base) + "/packs/" + pack + "/patches/" + version + ".json";
	}

	/**
	 * @param base   host root
	 * @param sha512 content hash
	 * @return the blob URL
	 */
	public static String blob(String base, String sha512) {
		return trim(base) + "/blobs/sha512/" + sha512;
	}

	/**
	 * @param base host root
	 * @param pack pack id
	 * @return the install page
	 */
	public static String page(String base, String pack) {
		return trim(base) + "/" + pack;
	}

	/**
	 * @param url a document URL
	 * @return its signature's URL
	 */
	public static String signature(String url) {
		return url + ".sig";
	}

	/**
	 * The path of a document under the host root, for uploading it.
	 *
	 * @param base host root
	 * @param url  a URL under it
	 * @return the path without the root and the leading slash
	 */
	public static String pathOf(String base, String url) {
		String root = trim(base) + "/";

		if (!url.startsWith(root)) {
			throw new IllegalArgumentException(url + " is not under " + root);
		}

		return url.substring(root.length());
	}

	private static String trim(String base) {
		return base.endsWith("/")
			? base.substring(0, base.length() - 1)
			: base;
	}
}
