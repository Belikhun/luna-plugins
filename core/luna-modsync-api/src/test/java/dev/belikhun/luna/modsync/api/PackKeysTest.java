package dev.belikhun.luna.modsync.api;

import dev.belikhun.luna.modsync.api.crypto.PackKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackKeysTest {
	@Test
	void signsAndVerifiesAcrossReloads(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("keys/signing.key");
		PackKeys made = PackKeys.loadOrCreate(file);
		PackKeys loaded = PackKeys.loadOrCreate(file);
		byte[] data = "{\"pack\":\"x\"}\n".getBytes(StandardCharsets.UTF_8);
		String signature = loaded.sign(data);

		assertEquals(made.publicKey(), loaded.publicKey());
		assertTrue(PackKeys.verify(made.publicKey(), data, signature + "\n"));
		assertTrue(made.fingerprint().matches("([0-9A-F]{4}-){7}[0-9A-F]{4}"));
	}

	@Test
	void refusesTamperingAndOtherKeys(@TempDir Path dir) throws IOException {
		PackKeys one = PackKeys.loadOrCreate(dir.resolve("a.key"));
		PackKeys two = PackKeys.loadOrCreate(dir.resolve("b.key"));
		byte[] data = "release".getBytes(StandardCharsets.UTF_8);
		String signature = one.sign(data);

		assertFalse(PackKeys.verify(one.publicKey(), "releasE".getBytes(StandardCharsets.UTF_8), signature));
		assertFalse(PackKeys.verify(two.publicKey(), data, signature));
		assertFalse(PackKeys.verify(one.publicKey(), data, "not base64!"));
		assertFalse(PackKeys.verify(one.publicKey(), data, null));
	}
}
