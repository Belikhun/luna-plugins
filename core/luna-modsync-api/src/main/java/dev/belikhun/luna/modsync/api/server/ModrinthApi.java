package dev.belikhun.luna.modsync.api.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The few Modrinth calls modsync makes: which files Modrinth hosts (by sha512, so a
 * release links its CDN instead of storing a copy), and a project's builds for one
 * loader and game version.
 */
public final class ModrinthApi {
	/** Where Modrinth serves files from; the only origin a release links besides the file host. */
	public static final String CDN = dev.belikhun.luna.modsync.api.net.PackUrls.MODRINTH_CDN;

	private static final String API = "https://api.modrinth.com/v2";
	private static final int BATCH = 200;

	/**
	 * A file Modrinth hosts.
	 *
	 * @param projectId     project id
	 * @param versionId     version id
	 * @param versionNumber the version's own number
	 * @param filename      file name
	 * @param url           CDN URL
	 * @param sha512        content hash
	 * @param size          bytes
	 * @param requires      project ids the version requires
	 */
	public record HostedFile(String projectId, String versionId, String versionNumber, String filename, String url, String sha512, long size, List<String> requires) {
	}

	private final Http http;
	private final String api;

	/**
	 * @param userAgent sent with every request
	 */
	public ModrinthApi(String userAgent) {
		this(userAgent, API);
	}

	/**
	 * @param userAgent sent with every request
	 * @param api       API root, for tests against a stand-in
	 */
	public ModrinthApi(String userAgent, String api) {
		this.http = new Http(userAgent);
		this.api = api;
	}

	/**
	 * Looks files up by content.
	 *
	 * @param hashes sha512 hashes
	 * @return the hosted file for each hash Modrinth knows; others are absent
	 * @throws IOException when Modrinth cannot be reached
	 */
	public Map<String, HostedFile> lookup(Collection<String> hashes) throws IOException {
		Map<String, HostedFile> found = new HashMap<>();
		List<String> all = new ArrayList<>(hashes);

		for (int start = 0; start < all.size(); start += BATCH) {
			List<String> batch = all.subList(start, Math.min(all.size(), start + BATCH));
			JsonObject body = new JsonObject();
			JsonArray list = new JsonArray();

			batch.forEach(list::add);
			body.add("hashes", list);
			body.addProperty("algorithm", "sha512");

			JsonObject answer = JsonParser.parseString(http.postJson(api + "/version_files", body.toString())).getAsJsonObject();

			for (Map.Entry<String, JsonElement> entry : answer.entrySet()) {
				HostedFile file = fileOf(entry.getValue().getAsJsonObject(), entry.getKey());

				if (file != null) {
					found.put(entry.getKey(), file);
				}
			}
		}

		return found;
	}

	/**
	 * A project's builds for one loader and game version, newest first.
	 *
	 * @param slug      project slug or id
	 * @param loader    loader id
	 * @param minecraft game version
	 * @return the primary file of each build
	 * @throws IOException when the project does not exist or Modrinth cannot be reached
	 */
	public List<HostedFile> versions(String slug, String loader, String minecraft) throws IOException {
		String query = "?loaders=" + encode("[\"" + loader + "\"]") + "&game_versions=" + encode("[\"" + minecraft + "\"]");
		String text = http.getText(api + "/project/" + encode(slug) + "/version" + query);

		if (text == null) {
			throw new IOException("Modrinth has no project " + slug);
		}

		List<HostedFile> files = new ArrayList<>();

		for (JsonElement element : JsonParser.parseString(text).getAsJsonArray()) {
			HostedFile file = fileOf(element.getAsJsonObject(), null);

			if (file != null) {
				files.add(file);
			}
		}

		return files;
	}

	/**
	 * Downloads a hosted file.
	 *
	 * @param file   the file
	 * @param target where to write it
	 * @throws IOException when it cannot be fetched
	 */
	public void download(HostedFile file, java.nio.file.Path target) throws IOException {
		http.download(file.url(), target, Math.max(file.size(), 1) + 1);
	}

	// the file matching the hash, or the version's primary file when no hash is given
	private static HostedFile fileOf(JsonObject version, String sha512) {
		JsonArray files = version.getAsJsonArray("files");

		if (files == null || files.isEmpty()) {
			return null;
		}

		JsonObject chosen = null;

		for (JsonElement element : files) {
			JsonObject file = element.getAsJsonObject();
			String hash = file.getAsJsonObject("hashes").get("sha512").getAsString();

			if (sha512 != null && hash.equals(sha512)) {
				chosen = file;
			}

			if (sha512 == null && file.has("primary") && file.get("primary").getAsBoolean()) {
				chosen = file;
			}
		}

		if (chosen == null) {
			if (sha512 != null) {
				return null;
			}

			chosen = files.get(0).getAsJsonObject();
		}

		String url = chosen.get("url").getAsString();

		if (!url.startsWith(CDN + "/")) {
			return null;
		}

		List<String> requires = new ArrayList<>();
		JsonArray dependencies = version.getAsJsonArray("dependencies");

		if (dependencies != null) {
			for (JsonElement element : dependencies) {
				JsonObject dependency = element.getAsJsonObject();
				JsonElement project = dependency.get("project_id");

				if ("required".equals(dependency.get("dependency_type").getAsString()) && project != null && !project.isJsonNull()) {
					requires.add(project.getAsString());
				}
			}
		}

		return new HostedFile(
			version.get("project_id").getAsString(),
			version.get("id").getAsString(),
			version.get("version_number").getAsString(),
			chosen.get("filename").getAsString(),
			url,
			chosen.getAsJsonObject("hashes").get("sha512").getAsString(),
			chosen.get("size").getAsLong(),
			requires
		);
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}
}
