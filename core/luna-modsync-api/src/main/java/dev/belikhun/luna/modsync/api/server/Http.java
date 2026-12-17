package dev.belikhun.luna.modsync.api.server;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

/**
 * The server's HTTP calls: Modrinth's API and the file host. Redirects are followed
 * here, unlike on clients, because the server only fetches what its operator asked
 * for and checks every file's hash itself.
 */
final class Http {
	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	private final HttpClient client = HttpClient.newBuilder()
		.connectTimeout(TIMEOUT)
		.followRedirects(HttpClient.Redirect.NORMAL)
		.build();
	private final String userAgent;

	Http(String userAgent) {
		this.userAgent = userAgent;
	}

	HttpRequest.Builder request(String url) {
		return HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofMinutes(10))
			.header("User-Agent", userAgent);
	}

	/** GET, returning null on 404. */
	String getText(String url) throws IOException {
		HttpResponse<String> response = send(request(url).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		if (response.statusCode() == 404) {
			return null;
		}

		check(response.statusCode(), url, response.body());

		return response.body();
	}

	String postJson(String url, String body) throws IOException {
		HttpRequest request = request(url)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
			.build();
		HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		check(response.statusCode(), url, response.body());

		return response.body();
	}

	int status(HttpRequest request) throws IOException {
		return send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	String sendText(HttpRequest request) throws IOException {
		HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		check(response.statusCode(), request.uri().toString(), response.body());

		return response.body();
	}

	/** Downloads to a file, refusing anything larger than the cap. */
	void download(String url, Path target, long maxBytes) throws IOException {
		download(url, target, maxBytes, null);
	}

	void download(String url, Path target, long maxBytes, String bearer) throws IOException {
		HttpRequest.Builder builder = request(url).GET();

		if (bearer != null && !bearer.isBlank()) {
			builder.header("Authorization", "Bearer " + bearer);
		}

		HttpResponse<InputStream> response = send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
		Path part = target.resolveSibling(target.getFileName() + ".part");

		try (InputStream body = response.body()) {
			check(response.statusCode(), url, "");
			Files.createDirectories(target.toAbsolutePath().getParent());

			try (var out = Files.newOutputStream(part)) {
				byte[] buffer = new byte[1 << 16];
				long total = 0;

				while (true) {
					int read = body.read(buffer);

					if (read < 0) {
						break;
					}

					total += read;

					if (total > maxBytes) {
						throw new IOException(url + " is larger than " + maxBytes + " bytes");
					}

					out.write(buffer, 0, read);
				}
			}

			Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(part);
		}
	}

	private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
		try {
			return client.send(request, handler);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();

			throw new IOException("interrupted");
		}
	}

	private static void check(int status, String url, String body) throws IOException {
		if (status / 100 == 2) {
			return;
		}

		String detail = body == null || body.isBlank()
			? ""
			: ": " + body.substring(0, Math.min(200, body.length()));

		throw new IOException("HTTP " + status + " from " + url + detail);
	}
}
