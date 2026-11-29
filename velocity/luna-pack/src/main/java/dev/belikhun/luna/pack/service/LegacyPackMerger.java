package dev.belikhun.luna.pack.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.pack.config.PackDefinition;
import dev.belikhun.luna.pack.model.PackFormat;
import dev.belikhun.luna.pack.model.ResolvedPack;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Folds a stack of packs into one zip for clients older than 1.20.3.
 *
 * Those clients hold a single server resource pack: every new offer replaces
 * the one before, so stacking lunaglyph under a themed pack leaves them with
 * only the last one sent (the glyphs turn into boxes). Here the stack is
 * merged the way a modern client would layer it: lowest priority first,
 * higher packs overriding file by file, except the files the game itself
 * merges across packs (fonts, lang, sounds.json, atlases), which are combined.
 * Each pack's overlays that apply to the client's format are folded into it
 * before merging, since the merged pack declares only that one format.
 *
 * The zip is written deterministically into the pack folder (served by the
 * same base URL as the packs) under a name keyed by the inputs, so the same
 * stack for the same format is built once and keeps one hash.
 *
 * A merged zip lives only as long as someone holds it: whenever a merge is
 * written, a player leaves or the catalog reloads, every merged zip that no
 * online player's session points at is deleted. Rebuilding one later gives
 * the same bytes (and hash) when the inputs are unchanged, so a returning
 * client still hits its own cache.
 */
public final class LegacyPackMerger {
	public static final String FILE_PREFIX = "_luna-merged-";
	private static final long FIXED_TIME = 315532800000L; // 1980-01-01, zip epoch
	private static final long MAX_ENTRY_BYTES = 64L * 1024 * 1024;
	/** A half-written `.tmp` older than this was left by a crash and is removed. */
	private static final long TEMP_STALE_MILLIS = 10L * 60 * 1000;
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	private static final Pattern FONT = Pattern.compile("assets/[^/]+/font/.+\\.json");
	private static final Pattern LANG = Pattern.compile("assets/[^/]+/lang/[^/]+\\.json");
	private static final Pattern SOUNDS = Pattern.compile("assets/[^/]+/sounds\\.json");
	private static final Pattern ATLAS = Pattern.compile("assets/[^/]+/atlases/.+\\.json");

	private final LunaLogger logger;
	private final Map<String, ResolvedPack> cache = new ConcurrentHashMap<>();
	private volatile Path packPath;
	private volatile String baseUrl;
	private volatile Supplier<Set<String>> inUse = Set::of;

	public LegacyPackMerger(LunaLogger logger) {
		this.logger = logger.scope("LegacyMerge");
	}

	/** The merged filenames online players hold right now; everything else is removable. */
	public void bindInUse(Supplier<Set<String>> inUse) {
		this.inUse = inUse == null ? Set::of : inUse;
	}

	public synchronized void configure(Path packPath, String baseUrl) {
		this.packPath = packPath == null ? null : packPath.normalize();
		this.baseUrl = baseUrl;
		cache.clear();
		cleanupUnused(null);
	}

	public static boolean isMergedFile(String filename) {
		return filename != null && filename.startsWith(FILE_PREFIX);
	}

	public boolean ready() {
		return packPath != null && baseUrl != null && !baseUrl.isBlank();
	}

	/**
	 * One pack standing for `packs` (already in load order, lowest priority
	 * first) on a client of `clientFormat`.
	 */
	public synchronized ResolvedPack merge(List<ResolvedPack> packs, PackFormat clientFormat) throws IOException {
		if (!ready()) {
			throw new IOException("Chưa cấu hình pack-path/base-url cho pack gộp.");
		}

		String key = cacheKey(packs, clientFormat);
		ResolvedPack cached = cache.get(key);
		String filename = FILE_PREFIX + key.substring(0, 16) + ".zip";
		Path target = packPath.resolve(filename);
		if (cached != null && Files.isRegularFile(target)) {
			return cached;
		}

		if (!Files.isRegularFile(target)) {
			long startedAt = System.nanoTime();
			byte[] zip = build(packs, clientFormat);
			Path temp = packPath.resolve(filename + ".tmp");
			Files.write(temp, zip);
			Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			logger.audit("Đã gộp " + packs.size() + " pack cho client định dạng " + clientFormat.render()
				+ " -> " + filename + " (" + zip.length + " byte, " + (System.nanoTime() - startedAt) / 1_000_000 + " ms)");
			cleanupUnused(filename);
		}

		boolean required = false;
		int priority = Integer.MIN_VALUE;
		List<String> names = new ArrayList<>();
		for (ResolvedPack pack : packs) {
			required |= pack.definition().required();
			priority = Math.max(priority, pack.definition().priority());
			names.add(pack.definition().name());
		}

		PackDefinition definition = new PackDefinition(
			String.join(" + ", names), filename, priority, required, true, List.of("*"), null);
		String base = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
		ResolvedPack merged = new ResolvedPack(definition, URI.create(base + filename), sha1Hex(Files.readAllBytes(target)),
			Files.size(target), true, "", null);
		cache.put(key, merged);
		return merged;
	}

	private String cacheKey(List<ResolvedPack> packs, PackFormat clientFormat) {
		StringBuilder builder = new StringBuilder("v1|").append(clientFormat.render());
		for (ResolvedPack pack : packs) {
			builder.append('|').append(pack.definition().normalizedName()).append(':').append(pack.sha1());
		}
		return sha1Hex(builder.toString().getBytes(StandardCharsets.UTF_8));
	}

	private byte[] build(List<ResolvedPack> packs, PackFormat clientFormat) throws IOException {
		Map<String, byte[]> merged = new TreeMap<>();
		byte[] icon = null;

		for (ResolvedPack pack : packs) {
			Path source = packPath.resolve(pack.definition().filename()).normalize();
			Layer layer = readLayer(source, clientFormat);
			if (layer.icon() != null) {
				icon = layer.icon();
			}

			for (Map.Entry<String, byte[]> entry : layer.files().entrySet()) {
				String path = entry.getKey();
				byte[] higher = entry.getValue();
				byte[] lower = merged.get(path);
				merged.put(path, lower == null ? higher : combine(path, lower, higher, pack));

				// A texture replaced without its animation file must not keep the lower one's.
				if (path.endsWith(".png") && !layer.files().containsKey(path + ".mcmeta")) {
					merged.remove(path + ".mcmeta");
				}
			}
		}

		JsonObject meta = new JsonObject();
		JsonObject packObject = new JsonObject();
		packObject.addProperty("pack_format", clientFormat.major());
		List<String> names = new ArrayList<>();
		for (ResolvedPack pack : packs) {
			names.add(pack.definition().name());
		}
		packObject.addProperty("description", "Luna: " + String.join(" + ", names));
		meta.add("pack", packObject);

		java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			put(zip, "pack.mcmeta", GSON.toJson(meta).getBytes(StandardCharsets.UTF_8));
			if (icon != null) {
				put(zip, "pack.png", icon);
			}
			for (Map.Entry<String, byte[]> entry : merged.entrySet()) {
				put(zip, entry.getKey(), entry.getValue());
			}
		}
		return bytes.toByteArray();
	}

	private void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
		ZipEntry entry = new ZipEntry(name);
		entry.setTime(FIXED_TIME);
		zip.putNextEntry(entry);
		zip.write(data);
		zip.closeEntry();
	}

	/** A pack's assets as a client of `format` sees them: base files, then the overlays that apply. */
	private Layer readLayer(Path source, PackFormat format) throws IOException {
		Map<String, byte[]> files = new TreeMap<>();
		byte[] icon = null;

		try (ZipFile zip = new ZipFile(source.toFile())) {
			List<String> overlays = applicableOverlays(zip, format);

			Enumeration<? extends ZipEntry> entries = zip.entries();
			Map<String, Map<String, ZipEntry>> overlayEntries = new TreeMap<>();
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				if (entry.isDirectory()) {
					continue;
				}

				String name = entry.getName();
				if (name.equals("pack.png")) {
					icon = read(zip, entry);
					continue;
				}
				if (name.startsWith("assets/")) {
					files.put(name, read(zip, entry));
					continue;
				}

				int slash = name.indexOf('/');
				if (slash > 0 && name.startsWith("assets/", slash + 1)) {
					String directory = name.substring(0, slash);
					if (overlays.contains(directory)) {
						overlayEntries.computeIfAbsent(directory, ignored -> new TreeMap<>()).put(name.substring(slash + 1), entry);
					}
				}
			}

			// Overlays stack in the order pack.mcmeta lists them, later ones on top.
			for (String directory : overlays) {
				Map<String, ZipEntry> layer = overlayEntries.get(directory);
				if (layer == null) {
					continue;
				}
				for (Map.Entry<String, ZipEntry> entry : layer.entrySet()) {
					files.put(entry.getKey(), read(zip, entry.getValue()));
				}
			}
		}

		return new Layer(files, icon);
	}

	private List<String> applicableOverlays(ZipFile zip, PackFormat format) {
		List<String> result = new ArrayList<>();
		ZipEntry metaEntry = zip.getEntry("pack.mcmeta");
		if (metaEntry == null) {
			return result;
		}

		try {
			JsonElement root = JsonParser.parseString(stripBom(new String(read(zip, metaEntry), StandardCharsets.UTF_8)));
			JsonObject overlays = root.getAsJsonObject().getAsJsonObject("overlays");
			if (overlays == null || !overlays.has("entries")) {
				return result;
			}

			for (JsonElement element : overlays.getAsJsonArray("entries")) {
				JsonObject entry = element.getAsJsonObject();
				if (!entry.has("directory")) {
					continue;
				}
				if (overlayApplies(entry, format)) {
					result.add(entry.get("directory").getAsString());
				}
			}
		} catch (Exception exception) {
			logger.warn("Không đọc được overlays trong pack.mcmeta: " + exception.getMessage());
		}
		return result;
	}

	private boolean overlayApplies(JsonObject entry, PackFormat format) {
		PackFormat min = null;
		PackFormat max = null;

		if (entry.has("min_format") && entry.has("max_format")) {
			min = PackFormat.parse(plain(entry.get("min_format")));
			max = PackFormat.parse(plain(entry.get("max_format")));
		} else if (entry.has("formats")) {
			JsonElement formats = entry.get("formats");
			if (formats.isJsonPrimitive()) {
				min = max = new PackFormat(formats.getAsInt(), 0);
			} else if (formats.isJsonArray() && formats.getAsJsonArray().size() >= 2) {
				min = new PackFormat(formats.getAsJsonArray().get(0).getAsInt(), 0);
				max = new PackFormat(formats.getAsJsonArray().get(1).getAsInt(), 0);
			} else if (formats.isJsonObject()) {
				JsonObject range = formats.getAsJsonObject();
				if (range.has("min_inclusive") && range.has("max_inclusive")) {
					min = new PackFormat(range.get("min_inclusive").getAsInt(), 0);
					max = new PackFormat(range.get("max_inclusive").getAsInt(), 0);
				}
			}
		}

		if (min == null || max == null) {
			return false;
		}
		return format.compareTo(min) >= 0 && format.compareTo(max) <= 0;
	}

	private static Object plain(JsonElement element) {
		if (element == null) {
			return null;
		}
		if (element.isJsonPrimitive()) {
			return element.getAsJsonPrimitive().isNumber() ? element.getAsNumber() : element.getAsString();
		}
		if (element.isJsonArray()) {
			List<Object> list = new ArrayList<>();
			for (JsonElement item : element.getAsJsonArray()) {
				list.add(plain(item));
			}
			return list;
		}
		return null;
	}

	/** `higher` comes from the pack with the higher priority. */
	private byte[] combine(String path, byte[] lower, byte[] higher, ResolvedPack higherPack) {
		boolean font = FONT.matcher(path).matches();
		boolean lang = LANG.matcher(path).matches();
		boolean sounds = SOUNDS.matcher(path).matches();
		boolean atlas = ATLAS.matcher(path).matches();
		if (!font && !lang && !sounds && !atlas) {
			return higher;
		}

		try {
			JsonObject low = parseObject(lower);
			JsonObject high = parseObject(higher);
			JsonObject out;
			if (font) {
				out = high.deepCopy();
				out.add("providers", concat(high.getAsJsonArray("providers"), low.getAsJsonArray("providers")));
			} else if (atlas) {
				out = high.deepCopy();
				out.add("sources", concat(low.getAsJsonArray("sources"), high.getAsJsonArray("sources")));
			} else if (lang) {
				out = low.deepCopy();
				for (Map.Entry<String, JsonElement> entry : high.entrySet()) {
					out.add(entry.getKey(), entry.getValue());
				}
			} else {
				out = low.deepCopy();
				for (Map.Entry<String, JsonElement> entry : high.entrySet()) {
					JsonElement previous = out.get(entry.getKey());
					JsonElement next = entry.getValue();
					if (previous == null || !previous.isJsonObject() || !next.isJsonObject()
						|| (next.getAsJsonObject().has("replace") && next.getAsJsonObject().get("replace").getAsBoolean())) {
						out.add(entry.getKey(), next);
						continue;
					}
					JsonObject event = next.getAsJsonObject().deepCopy();
					event.add("sounds", concat(previous.getAsJsonObject().getAsJsonArray("sounds"), next.getAsJsonObject().getAsJsonArray("sounds")));
					out.add(entry.getKey(), event);
				}
			}
			return GSON.toJson(out).getBytes(StandardCharsets.UTF_8);
		} catch (Exception exception) {
			logger.warn("Không gộp được " + path + " (" + exception.getMessage() + "), dùng bản của "
				+ higherPack.definition().name() + ".");
			return higher;
		}
	}

	private static JsonArray concat(JsonArray first, JsonArray second) {
		JsonArray out = new JsonArray();
		if (first != null) {
			out.addAll(first);
		}
		if (second != null) {
			out.addAll(second);
		}
		return out;
	}

	private static JsonObject parseObject(byte[] data) {
		return JsonParser.parseString(stripBom(new String(data, StandardCharsets.UTF_8))).getAsJsonObject();
	}

	private static String stripBom(String text) {
		return text.startsWith("﻿") ? text.substring(1) : text;
	}

	private static byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
		if (entry.getSize() > MAX_ENTRY_BYTES) {
			throw new IOException("Mục quá lớn trong pack: " + entry.getName());
		}
		try (InputStream input = zip.getInputStream(entry)) {
			return input.readAllBytes();
		}
	}

	/**
	 * Delete every merged zip no online player holds, except `keep` (the one
	 * just built, about to be offered). Leftover `.tmp` files go once stale.
	 */
	public synchronized void cleanupUnused(String keep) {
		Path dir = packPath;
		if (dir == null || !Files.isDirectory(dir)) {
			return;
		}

		Set<String> held = new HashSet<>();
		try {
			held.addAll(inUse.get());
		} catch (RuntimeException exception) {
			logger.warn("Không lấy được danh sách pack gộp đang dùng, bỏ qua dọn dẹp: " + exception.getMessage());
			return;
		}
		if (keep != null) {
			held.add(keep);
		}

		long tempCutoff = System.currentTimeMillis() - TEMP_STALE_MILLIS;
		int removed = 0;
		try (var stream = Files.list(dir)) {
			for (Path file : stream.toList()) {
				String name = file.getFileName().toString();
				if (!isMergedFile(name) || held.contains(name)) {
					continue;
				}
				if (name.endsWith(".tmp")) {
					if (Files.getLastModifiedTime(file).toMillis() >= tempCutoff) {
						continue;
					}
				} else if (!name.endsWith(".zip")) {
					continue;
				}
				if (Files.deleteIfExists(file)) {
					removed++;
					logger.audit("Đã xoá pack gộp không còn ai dùng: " + name);
				}
			}
		} catch (IOException exception) {
			logger.warn("Không dọn được pack gộp cũ: " + exception.getMessage());
		}

		if (removed > 0) {
			cache.values().removeIf(pack -> !held.contains(pack.definition().filename()));
		}
	}

	private static String sha1Hex(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private record Layer(Map<String, byte[]> files, byte[] icon) {
	}
}
