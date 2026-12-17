package dev.belikhun.luna.modsync.api.server;

import dev.belikhun.luna.modsync.api.net.PackUrls;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.file.Path;

/**
 * Writes to the file host ({@code luna-dl}). Reads are public; writes carry a token
 * scoped to the pack's namespace.
 *
 * <pre>
 * HEAD /blobs/sha512/&lt;hash&gt;           is it there
 * PUT  /api/blobs/sha512/&lt;hash&gt;       store content; the host checks the hash
 * PUT  /api/files/&lt;path&gt;               store a named document
 * </pre>
 */
public final class DlClient {
	private final Http http;
	private final String base;
	private final String token;

	/**
	 * @param base      host root
	 * @param token     write token
	 * @param userAgent sent with every request
	 */
	public DlClient(String base, String token, String userAgent) {
		this.http = new Http(userAgent);
		this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
		this.token = token;
	}

	/**
	 * Whether the host already holds some content.
	 *
	 * @param sha512 content hash
	 * @return true when it does
	 * @throws IOException when the host cannot be reached
	 */
	public boolean hasBlob(String sha512) throws IOException {
		// blobs are closed to anonymous readers; an upload token may read them
		HttpRequest request = http.request(PackUrls.blob(base, sha512))
			.header("Authorization", "Bearer " + token)
			.method("HEAD", HttpRequest.BodyPublishers.noBody())
			.build();
		int status = http.status(request);

		if (status == 200) {
			return true;
		}

		if (status == 404) {
			return false;
		}

		throw new IOException("HTTP " + status + " asking the file host for a blob");
	}

	/**
	 * Uploads content.
	 *
	 * @param sha512 content hash, which the host checks
	 * @param file   the content
	 * @throws IOException when the upload fails
	 */
	public void putBlob(String sha512, Path file) throws IOException {
		HttpRequest request = http.request(base + "/api/blobs/sha512/" + sha512)
			.header("Authorization", "Bearer " + token)
			.header("Content-Type", "application/octet-stream")
			.PUT(HttpRequest.BodyPublishers.ofFile(file))
			.build();

		http.sendText(request);
	}

	/**
	 * Stores a named document.
	 *
	 * @param path        path under the host root, e.g. {@code packs/x/channel.json}
	 * @param data        the bytes
	 * @param contentType MIME type
	 * @throws IOException when the upload fails
	 */
	public void putFile(String path, byte[] data, String contentType) throws IOException {
		HttpRequest request = http.request(base + "/api/files/" + path)
			.header("Authorization", "Bearer " + token)
			.header("Content-Type", contentType)
			.PUT(HttpRequest.BodyPublishers.ofByteArray(data))
			.build();

		http.sendText(request);
	}

	/**
	 * The host root.
	 *
	 * @return the base URL
	 */
	public String base() {
		return base;
	}
}
