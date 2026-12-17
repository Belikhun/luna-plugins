package dev.belikhun.luna.modsync.api.crypto;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * sha512, the one content hash modsync uses: it is what Modrinth indexes files by,
 * so a mod can be found on Modrinth's CDN from the hash alone.
 */
public final class Hashes {
	private static final Pattern SHA512_HEX = Pattern.compile("[0-9a-f]{128}");

	private Hashes() {
	}

	/**
	 * A fresh sha512 digest.
	 *
	 * @return the digest
	 */
	public static MessageDigest sha512() {
		return digest("SHA-512");
	}

	/**
	 * Hashes a file.
	 *
	 * @param file the file
	 * @return lower-case hex
	 * @throws IOException when the file cannot be read
	 */
	public static String sha512(Path file) throws IOException {
		MessageDigest digest = sha512();
		byte[] buffer = new byte[1 << 16];

		try (InputStream input = Files.newInputStream(file)) {
			while (true) {
				int read = input.read(buffer);

				if (read < 0) {
					break;
				}

				digest.update(buffer, 0, read);
			}
		}

		return hex(digest.digest());
	}

	/**
	 * Hashes bytes.
	 *
	 * @param data the bytes
	 * @return lower-case hex
	 */
	public static String sha512(byte[] data) {
		return hex(sha512().digest(data));
	}

	/**
	 * sha256 of bytes, for key fingerprints.
	 *
	 * @param data the bytes
	 * @return the raw digest
	 */
	public static byte[] sha256(byte[] data) {
		return digest("SHA-256").digest(data);
	}

	/**
	 * Lower-case hex.
	 *
	 * @param bytes the bytes
	 * @return hex
	 */
	public static String hex(byte[] bytes) {
		return HexFormat.of().formatHex(bytes);
	}

	/**
	 * Whether a string is a lower-case sha512 hex digest.
	 *
	 * @param value the string
	 * @return true when it is
	 */
	public static boolean isSha512(String value) {
		return value != null && SHA512_HEX.matcher(value).matches();
	}

	private static MessageDigest digest(String algorithm) {
		try {
			return MessageDigest.getInstance(algorithm);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(algorithm + " is missing from this JVM", e);
		}
	}
}
