package dev.belikhun.luna.modsync.api.crypto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * The pack's Ed25519 signing key. Every channel, manifest and patch is signed over
 * its exact bytes, with the signature beside it as {@code <name>.sig} (base64), so
 * nothing has to be canonicalised and the file host only ever stores bytes.
 */
public final class PackKeys {
	private static final String ALGORITHM = "Ed25519";

	private final PrivateKey privateKey;
	private final String publicKey;

	private PackKeys(PrivateKey privateKey, String publicKey) {
		this.privateKey = privateKey;
		this.publicKey = publicKey;
	}

	/**
	 * Loads the key at a path, generating one there first when there is none. The
	 * file holds the private key (PKCS#8, base64) and the public key on a second
	 * line, and is written owner-only where the filesystem allows.
	 *
	 * @param file the key file
	 * @return the key
	 * @throws IOException when the file cannot be read or written
	 */
	public static PackKeys loadOrCreate(Path file) throws IOException {
		if (Files.exists(file)) {
			return load(file);
		}

		KeyPair pair;

		try {
			pair = KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair();
		} catch (GeneralSecurityException e) {
			throw new IOException("this JVM cannot make Ed25519 keys", e);
		}

		String privateText = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
		String publicText = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());

		Files.createDirectories(file.toAbsolutePath().getParent());

		Path temp = file.resolveSibling(file.getFileName() + ".tmp");

		Files.writeString(temp, privateText + "\n" + publicText + "\n", StandardCharsets.US_ASCII);
		restrict(temp);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

		return new PackKeys(pair.getPrivate(), publicText);
	}

	/**
	 * Loads an existing key file.
	 *
	 * @param file the key file
	 * @return the key
	 * @throws IOException when it is missing or malformed
	 */
	public static PackKeys load(Path file) throws IOException {
		String[] lines = Files.readString(file, StandardCharsets.US_ASCII).trim().split("\\s+");

		if (lines.length != 2) {
			throw new IOException("key file is not a private and a public key: " + file);
		}

		try {
			KeyFactory factory = KeyFactory.getInstance(ALGORITHM);
			PrivateKey privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(lines[0])));

			decodePublic(lines[1]);

			return new PackKeys(privateKey, lines[1]);
		} catch (GeneralSecurityException | IllegalArgumentException e) {
			throw new IOException("key file is malformed: " + file, e);
		}
	}

	/**
	 * The public key, base64 X.509, as clients pin it.
	 *
	 * @return the key
	 */
	public String publicKey() {
		return publicKey;
	}

	/**
	 * The fingerprint players can compare against the pack page.
	 *
	 * @return see {@link #fingerprint(String)}
	 */
	public String fingerprint() {
		return fingerprint(publicKey);
	}

	/**
	 * Signs bytes.
	 *
	 * @param data the exact bytes that will be published
	 * @return base64 signature
	 */
	public String sign(byte[] data) {
		try {
			Signature signature = Signature.getInstance(ALGORITHM);

			signature.initSign(privateKey);
			signature.update(data);

			return Base64.getEncoder().encodeToString(signature.sign());
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("signing failed", e);
		}
	}

	/**
	 * Checks a detached signature.
	 *
	 * @param publicKey base64 X.509 public key
	 * @param data      the bytes as downloaded
	 * @param signature base64 signature, surrounding whitespace allowed
	 * @return true only when the signature is valid for these bytes and this key
	 */
	public static boolean verify(String publicKey, byte[] data, String signature) {
		if (publicKey == null || signature == null) {
			return false;
		}

		try {
			Signature verifier = Signature.getInstance(ALGORITHM);

			verifier.initVerify(decodePublic(publicKey));
			verifier.update(data);

			return verifier.verify(Base64.getDecoder().decode(signature.trim()));
		} catch (GeneralSecurityException | IllegalArgumentException e) {
			return false;
		}
	}

	/**
	 * A short, readable fingerprint of a public key: the first 16 bytes of its sha256
	 * in eight upper-case groups.
	 *
	 * @param publicKey base64 X.509 public key
	 * @return e.g. {@code 3F2A-91B0-…}
	 */
	public static String fingerprint(String publicKey) {
		String hex = Hashes.hex(Hashes.sha256(Base64.getDecoder().decode(publicKey))).toUpperCase(java.util.Locale.ROOT);
		StringBuilder out = new StringBuilder();

		for (int i = 0; i < 32; i += 4) {
			if (out.length() > 0) {
				out.append('-');
			}

			out.append(hex, i, i + 4);
		}

		return out.toString();
	}

	private static PublicKey decodePublic(String publicKey) throws GeneralSecurityException {
		return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)));
	}

	private static void restrict(Path file) {
		try {
			Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
		} catch (UnsupportedOperationException | IOException ignored) {
			// not a POSIX filesystem; the server's directory permissions are what protect it
		}
	}
}
