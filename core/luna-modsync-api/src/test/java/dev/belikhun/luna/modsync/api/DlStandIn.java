package dev.belikhun.luna.modsync.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.belikhun.luna.modsync.api.crypto.Hashes;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An in-memory luna-dl: the same routes, a fixed token, and a count of uploads.
 */
final class DlStandIn implements AutoCloseable {
	static final String TOKEN = "test-token";
	static final String DOWNLOAD_KEY = "test-download-key";

	final Map<String, byte[]> files = new ConcurrentHashMap<>();
	int blobUploads;

	private final HttpServer server;

	DlStandIn() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", this::handle);
		server.start();
	}

	String base() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private void handle(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath().substring(1);
		String method = exchange.getRequestMethod();

		if (method.equals("PUT")) {
			if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
				send(exchange, 401, new byte[0]);

				return;
			}

			byte[] body = exchange.getRequestBody().readAllBytes();

			if (path.startsWith("api/blobs/sha512/")) {
				String hash = path.substring("api/blobs/sha512/".length());

				if (!Hashes.sha512(body).equals(hash)) {
					send(exchange, 400, new byte[0]);

					return;
				}

				files.put("blobs/sha512/" + hash, body);
				blobUploads++;
			} else if (path.startsWith("api/files/")) {
				files.put(path.substring("api/files/".length()), body);
			}

			send(exchange, 200, "{}".getBytes());

			return;
		}

		byte[] data = files.get(path);
		String authorization = exchange.getRequestHeaders().getFirst("Authorization");
		boolean keyed = ("Bearer " + DOWNLOAD_KEY).equals(authorization) || ("Bearer " + TOKEN).equals(authorization);

		// as luna-dl does: a blob without a key is answered as if it were not there
		if (data == null || (path.startsWith("blobs/") && !keyed)) {
			send(exchange, 404, new byte[0]);

			return;
		}

		if (method.equals("HEAD")) {
			exchange.sendResponseHeaders(200, -1);
			exchange.close();

			return;
		}

		send(exchange, 200, data);
	}

	private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
		exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);

		if (body.length > 0) {
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(body);
			}
		}

		exchange.close();
	}

	@Override
	public void close() {
		server.stop(0);
	}
}
