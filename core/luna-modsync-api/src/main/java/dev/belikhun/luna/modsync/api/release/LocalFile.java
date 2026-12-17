package dev.belikhun.luna.modsync.api.release;

import dev.belikhun.luna.modsync.api.format.FilePolicy;

import java.nio.file.Path;

/**
 * A file in the server's client tree, hashed and given its policy.
 *
 * @param path   pack path
 * @param file   the file on the server
 * @param sha512 content hash
 * @param size   bytes
 * @param policy how clients treat it
 */
public record LocalFile(String path, Path file, String sha512, long size, FilePolicy policy) {
}
