package dev.belikhun.luna.pack.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.pack.config.PackDefinition;
import dev.belikhun.luna.pack.model.PackFormat;
import dev.belikhun.luna.pack.model.ResolvedPack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyPackMergerTest {
	@TempDir
	Path tempDir;

	private LegacyPackMerger merger() {
		LegacyPackMerger merger = new LegacyPackMerger(LunaLogger.forLogger(Logger.getLogger("test"), false));
		merger.configure(tempDir, "https://example.test/packs/");
		return merger;
	}

	@Test
	void mergesStackForOneSlotClient() throws IOException {
		Map<String, String> glyph = new LinkedHashMap<>();
		glyph.put("pack.mcmeta", "{\"pack\":{\"pack_format\":64,\"supported_formats\":[1,64]}}");
		glyph.put("assets/minecraft/font/default.json", "{\"providers\":[{\"type\":\"bitmap\",\"file\":\"lunaglyph:font/0.png\",\"chars\":[\"\\uE000\"]}]}");
		glyph.put("assets/lunaglyph/textures/font/0.png", "GLYPH");
		glyph.put("assets/minecraft/textures/block/stone.png", "LOW-STONE");
		glyph.put("assets/minecraft/textures/block/water_still.png", "LOW-WATER");
		glyph.put("assets/minecraft/textures/block/water_still.png.mcmeta", "{\"animation\":{}}");
		glyph.put("assets/minecraft/lang/en_us.json", "{\"a\":\"low\",\"b\":\"low\"}");

		Map<String, String> theme = new LinkedHashMap<>();
		theme.put("pack.mcmeta", "{\"pack\":{\"pack_format\":15},\"overlays\":{\"entries\":["
			+ "{\"formats\":[15,15],\"directory\":\"ov15\"},{\"formats\":[30,40],\"directory\":\"ov30\"}]}}");
		theme.put("assets/minecraft/font/default.json", "{\"providers\":[{\"type\":\"space\",\"advances\":{\" \":4}}]}");
		theme.put("assets/minecraft/textures/block/stone.png", "HIGH-STONE");
		theme.put("assets/minecraft/textures/block/water_still.png", "HIGH-WATER");
		theme.put("assets/minecraft/lang/en_us.json", "{\"b\":\"high\"}");
		theme.put("ov15/assets/minecraft/textures/block/dirt.png", "OV15-DIRT");
		theme.put("ov30/assets/minecraft/textures/block/dirt.png", "OV30-DIRT");
		theme.put("credits.txt", "x");

		ResolvedPack low = pack("lunaglyph", 1, true, glyph);
		ResolvedPack high = pack("christmas", 3, false, theme);

		ResolvedPack merged = merger().merge(List.of(low, high), new PackFormat(15, 0));

		assertTrue(merged.definition().required());
		assertEquals(3, merged.definition().priority());
		assertEquals("https://example.test/packs/" + merged.definition().filename(), merged.url().toString());

		try (ZipFile zip = new ZipFile(tempDir.resolve(merged.definition().filename()).toFile())) {
			JsonObject meta = JsonParser.parseString(read(zip, "pack.mcmeta")).getAsJsonObject().getAsJsonObject("pack");
			assertEquals(15, meta.get("pack_format").getAsInt());

			JsonArray providers = JsonParser.parseString(read(zip, "assets/minecraft/font/default.json"))
				.getAsJsonObject().getAsJsonArray("providers");
			assertEquals(2, providers.size());
			assertEquals("space", providers.get(0).getAsJsonObject().get("type").getAsString());
			assertEquals("bitmap", providers.get(1).getAsJsonObject().get("type").getAsString());

			assertEquals("GLYPH", read(zip, "assets/lunaglyph/textures/font/0.png"));
			assertEquals("HIGH-STONE", read(zip, "assets/minecraft/textures/block/stone.png"));
			assertEquals("OV15-DIRT", read(zip, "assets/minecraft/textures/block/dirt.png"));
			assertNull(zip.getEntry("assets/minecraft/textures/block/water_still.png.mcmeta"));
			assertNull(zip.getEntry("credits.txt"));
			assertNull(zip.getEntry("ov15/assets/minecraft/textures/block/dirt.png"));

			JsonObject lang = JsonParser.parseString(read(zip, "assets/minecraft/lang/en_us.json")).getAsJsonObject();
			assertEquals("low", lang.get("a").getAsString());
			assertEquals("high", lang.get("b").getAsString());
		}
	}

	@Test
	void sameInputsGiveSameFile() throws IOException {
		Map<String, String> a = Map.of("pack.mcmeta", "{\"pack\":{\"pack_format\":15}}", "assets/minecraft/textures/a.png", "A");
		Map<String, String> b = Map.of("pack.mcmeta", "{\"pack\":{\"pack_format\":15}}", "assets/minecraft/textures/b.png", "B");
		List<ResolvedPack> stack = List.of(pack("a", 0, false, a), pack("b", 1, false, b));

		ResolvedPack first = merger().merge(stack, new PackFormat(15, 0));
		byte[] bytes = Files.readAllBytes(tempDir.resolve(first.definition().filename()));
		Files.delete(tempDir.resolve(first.definition().filename()));
		ResolvedPack second = merger().merge(stack, new PackFormat(15, 0));

		assertEquals(first.sha1(), second.sha1());
		assertArrayEquals(bytes, Files.readAllBytes(tempDir.resolve(second.definition().filename())));
	}

	private ResolvedPack pack(String name, int priority, boolean required, Map<String, String> files) throws IOException {
		Path zip = tempDir.resolve(name + ".zip");
		try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
			for (Map.Entry<String, String> entry : files.entrySet()) {
				out.putNextEntry(new ZipEntry(entry.getKey()));
				out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
				out.closeEntry();
			}
		}
		PackDefinition definition = new PackDefinition(name, name + ".zip", priority, required, true, List.of("*"), null);
		return new ResolvedPack(definition, URI.create("https://example.test/packs/" + name + ".zip"),
			name + "-sha", Files.size(zip), true, "", null);
	}

	private static String read(ZipFile zip, String name) throws IOException {
		ZipEntry entry = zip.getEntry(name);
		assertTrue(entry != null, "missing " + name);
		return new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8);
	}
}
