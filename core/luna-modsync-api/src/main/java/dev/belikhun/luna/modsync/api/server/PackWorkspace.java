package dev.belikhun.luna.modsync.api.server;

import com.google.gson.JsonObject;
import dev.belikhun.luna.modsync.api.crypto.Hashes;
import dev.belikhun.luna.modsync.api.crypto.PackKeys;
import dev.belikhun.luna.modsync.api.format.FormatException;
import dev.belikhun.luna.modsync.api.format.ManifestFile;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import dev.belikhun.luna.modsync.api.format.PackChannel;
import dev.belikhun.luna.modsync.api.format.PackManifest;
import dev.belikhun.luna.modsync.api.format.PackPatch;
import dev.belikhun.luna.modsync.api.format.PatchOp;
import dev.belikhun.luna.modsync.api.net.PackUrls;
import dev.belikhun.luna.modsync.api.paths.PackPaths;
import dev.belikhun.luna.modsync.api.paths.SelfJar;
import dev.belikhun.luna.modsync.api.plan.HashCache;
import dev.belikhun.luna.modsync.api.release.LocalFile;
import dev.belikhun.luna.modsync.api.release.PackDefinition;
import dev.belikhun.luna.modsync.api.release.ReleaseBuilder;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The server's side of a pack: the client tree an operator edits, the releases made
 * from it, the signing key, and the commands that move between them. Lives in
 * {@code <instance>/modsync/}:
 *
 * <pre>
 * pack.json            the pack definition
 * server.json          file host, token, gate mode (secret)
 * keys/signing.key     Ed25519 key (secret, owner-only)
 * client/              the pack as a client's game directory holds it
 * releases/&lt;n&gt;/        each published release, as uploaded
 * cache/hashes.tsv     hash cache for the client tree
 * report.json          the last command's outcome
 * </pre>
 *
 * Every method returns a {@link Report} and logs progress through the consumer it is
 * given; none of them prints.
 */
public final class PackWorkspace {
	private static final long MAX_URL_DOWNLOAD = 1L << 30;

	// what a client install holds besides the pack: the player's own state, caches and
	// launcher files. Compared lower-case against the first path segment.
	private static final Set<String> IMPORT_SKIP_ROOTS = Set.of(
		"saves",
		"screenshots",
		"logs",
		"crash-reports",
		"versions",
		"libraries",
		"assets",
		"natives",
		"server-resource-packs",
		"distant_horizons_server_data",
		"journeymap",
		"xaero",
		"xaerominimap",
		"xaeroworldmap",
		"local",
		"downloads",
		"debug",
		"profilekeys",
		".mixin.out",
		".cache",
		".fabric",
		"essential",
		"backups",
		"schematics",
		"replay_recordings",
		"irisupdate-info.json"
	);

	private static final Set<String> IMPORT_SKIP_FILES = Set.of(
		"usercache.json",
		"launcher_profiles.json",
		"optionsof.txt",
		"optionsshaders.txt",
		"options.amecsapi.txt",
		"servers.dat",
		"servers.dat_old",
		"usernamecache.json",
		"command_history.txt",
		"realms_persistence.json",
		"hotbar.nbt",
		"minecraftinstance.json",
		"manifest.json",
		"modlist.html",
		"instance.cfg",
		"mmc-pack.json",
		"modrinth.index.json",
		"profile.json"
	);

	private final Path root;
	private final String userAgent;
	private final Path selfJar;

	/**
	 * @param root      the {@code modsync} directory of the instance
	 * @param userAgent sent with every request
	 */
	public PackWorkspace(Path root, String userAgent) {
		this(root, userAgent, null);
	}

	/**
	 * @param root      the {@code modsync} directory of the instance
	 * @param userAgent sent with every request
	 * @param selfJar   the running mod's jar, which every release ships so clients update the mod too; null for none
	 */
	public PackWorkspace(Path root, String userAgent, Path selfJar) {
		this.root = root.toAbsolutePath().normalize();
		this.userAgent = userAgent;
		this.selfJar = selfJar;
	}

	/**
	 * @return the client tree
	 */
	public Path clientTree() {
		return root.resolve("client");
	}

	/**
	 * @return whether {@code pack.json} exists
	 */
	public boolean isInitialised() {
		return Files.isRegularFile(root.resolve("pack.json"));
	}

	/**
	 * Reads the pack definition.
	 *
	 * @return the definition
	 * @throws IOException when it is missing or malformed
	 */
	public PackDefinition definition() throws IOException {
		Path file = root.resolve("pack.json");

		if (!Files.isRegularFile(file)) {
			throw new IOException("no pack here yet: run modsync init");
		}

		try {
			return PackDefinition.read(Files.readAllBytes(file));
		} catch (FormatException | com.google.gson.JsonParseException e) {
			throw new IOException(e.getMessage(), e);
		}
	}

	/**
	 * Reads the server settings.
	 *
	 * @return the settings, defaults when the file is missing
	 * @throws IOException when it is malformed
	 */
	public ServerConfig config() throws IOException {
		Path file = root.resolve("server.json");

		if (!Files.isRegularFile(file)) {
			return ServerConfig.defaults();
		}

		try {
			return ServerConfig.read(Files.readAllBytes(file));
		} catch (FormatException | com.google.gson.JsonParseException e) {
			throw new IOException("server.json: " + e.getMessage(), e);
		}
	}

	/**
	 * The signing key, made on first use.
	 *
	 * @return the key
	 * @throws IOException when it cannot be read or made
	 */
	public PackKeys keys() throws IOException {
		return PackKeys.loadOrCreate(root.resolve("keys").resolve("signing.key"));
	}

	/**
	 * The newest published release.
	 *
	 * @return its manifest, or empty before the first release
	 * @throws IOException when a stored release cannot be read
	 */
	public Optional<PackManifest> latest() throws IOException {
		List<Integer> versions = releaseNumbers();

		if (versions.isEmpty()) {
			return Optional.empty();
		}

		return Optional.of(release(versions.get(versions.size() - 1)));
	}

	/**
	 * A stored release.
	 *
	 * @param version release number
	 * @return its manifest
	 * @throws IOException when it was never published from here
	 */
	public PackManifest release(int version) throws IOException {
		Path file = releaseDir(version).resolve("manifest.json");

		if (!Files.isRegularFile(file)) {
			throw new IOException("there is no release " + version);
		}

		try {
			return ModsyncJson.readManifest(Files.readAllBytes(file));
		} catch (FormatException e) {
			throw new IOException("release " + version + ": " + e.getMessage(), e);
		}
	}

	/**
	 * Creates the pack: definition, settings, signing key and an empty client tree.
	 *
	 * @param pack          pack id
	 * @param name          display name
	 * @param loader        loader id of this server
	 * @param minecraft     game version of this server
	 * @param loaderVersion loader build of this server
	 * @param hosts         addresses players join on
	 * @return the outcome
	 */
	public Report init(String pack, String name, String loader, String minecraft, String loaderVersion, List<String> hosts) {
		if (isInitialised()) {
			return Report.fail("this server already has a pack: " + root.resolve("pack.json"));
		}

		if (!ModsyncJson.isPackId(pack)) {
			return Report.fail("a pack id is lower-case letters, digits and dashes: " + pack);
		}

		try {
			Files.createDirectories(clientTree());

			List<String> lowered = new ArrayList<>();

			for (String host : hosts) {
				lowered.add(host.toLowerCase(Locale.ROOT));
			}

			PackDefinition definition = new PackDefinition(pack, name, loader, minecraft, loaderVersion, lowered, List.of(), Map.of(), null, null);

			Files.write(root.resolve("pack.json"), ModsyncJson.write(definition));

			if (!Files.exists(root.resolve("server.json"))) {
				writeConfig(ServerConfig.defaults());
			}

			PackKeys keys = keys();

			return Report.ok("created pack " + pack, List.of(
				"client tree: " + clientTree(),
				"key fingerprint: " + keys.fingerprint(),
				"next: put the upload token in " + root.resolve("server.json") + ", then modsync import or add files, then modsync publish"
			));
		} catch (IOException e) {
			return Report.fail("init failed: " + e.getMessage());
		}
	}

	/**
	 * Fills the client tree from an installed client: a directory or a zip of one.
	 * Only what belongs to the pack is taken; the player's worlds, settings, caches and
	 * the launcher's files are left out.
	 *
	 * @param source  a game directory, or a zip of one (a wrapping folder is fine)
	 * @param replace clear a client tree that already has files
	 * @param log     progress
	 * @return the outcome
	 */
	public Report importFrom(Path source, boolean replace, Consumer<String> log) {
		try {
			definition();

			Path tree = clientTree();

			if (hasFiles(tree) && !replace) {
				return Report.fail("the client tree already has files; import --replace clears it first");
			}

			deleteTree(tree);
			Files.createDirectories(tree);

			Map<String, String> skipped = new TreeMap<>();
			int copied;

			if (Files.isDirectory(source)) {
				copied = importDirectory(source, tree, skipped, log);
			} else if (Files.isRegularFile(source)) {
				copied = importZip(source, tree, skipped, log);
			} else {
				return Report.fail("nothing to import at " + source);
			}

			List<String> lines = new ArrayList<>();

			for (Map.Entry<String, String> entry : skipped.entrySet()) {
				lines.add("skipped " + entry.getKey() + " (" + entry.getValue() + ")");
			}

			return Report.ok("imported " + copied + " files into the client tree, skipped " + skipped.size(), lines);
		} catch (IOException e) {
			return Report.fail("import failed: " + e.getMessage());
		}
	}

	/**
	 * What the next release would change, without publishing anything.
	 *
	 * @param log progress
	 * @return the outcome; its lines are the changes
	 */
	public Report status(Consumer<String> log) {
		try {
			PackDefinition definition = definition();
			PackManifest previous = latest().orElse(null);
			ReleaseBuilder.Scan scan = scan(definition, log);
			Map<String, List<String>> placeholder = new HashMap<>();

			for (LocalFile file : scan.files()) {
				placeholder.put(file.sha512(), List.of("https://pending.invalid/"));
			}

			ReleaseBuilder.Release release = ReleaseBuilder.build(definition, scan.files(), placeholder, previous, "", Instant.now());
			List<String> lines = describe(release.patch());

			for (Map.Entry<String, String> entry : scan.skipped().entrySet()) {
				lines.add("skipped " + entry.getKey() + " (" + entry.getValue() + ")");
			}

			String current = previous == null
				? "no release yet"
				: "release " + previous.version();
			String summary = release.patch().opList().isEmpty()
				? current + "; nothing changed"
				: current + "; the next release would make " + release.patch().opList().size() + " changes, " + megabytes(release.patch().downloadBytes()) + " to download";

			return Report.ok(summary, lines);
		} catch (IOException e) {
			return Report.fail("status failed: " + e.getMessage());
		}
	}

	/**
	 * Builds, signs and uploads the next release, which then becomes the one this
	 * server requires. Safe to run again after a failure: content already on the host
	 * is not uploaded twice, and the channel is written last, so a release nobody can
	 * see yet is all a failure leaves behind.
	 *
	 * @param notes what changed, in the author's words
	 * @param force publish even when nothing changed
	 * @param log   progress
	 * @return the outcome
	 */
	public Report publish(String notes, boolean force, Consumer<String> log) {
		try {
			PackDefinition definition = definition();
			ServerConfig config = config();

			if (config.uploadToken().isEmpty()) {
				return Report.fail("no upload token: set token in " + root.resolve("server.json") + " or MODSYNC_DL_TOKEN in the environment");
			}

			PackKeys keys = keys();
			PackManifest previous = latest().orElse(null);

			for (String change : SelfJar.install(clientTree(), selfJar, SelfJar.fileName(definition.loader(), definition.minecraft()))) {
				log.accept("luna-modsync: " + change);
			}

			ReleaseBuilder.Scan scan = scan(definition, log);

			if (scan.files().isEmpty()) {
				return Report.fail("the client tree is empty: " + clientTree());
			}

			DlClient dl = new DlClient(config.baseUrl(), config.uploadToken(), userAgent);
			Map<String, List<String>> urls = new HashMap<>();
			Map<String, LocalFile> uploads = new LinkedHashMap<>();

			resolveSources(scan.files(), previous, config, urls, uploads, log);

			ReleaseBuilder.Release release = ReleaseBuilder.build(definition, scan.files(), urls, previous, notes, Instant.now());

			if (previous != null && release.patch().opList().isEmpty() && !force) {
				return Report.fail("nothing changed since release " + previous.version() + "; publish --force makes one anyway");
			}

			upload(dl, uploads, log);

			PackManifest manifest = release.manifest();
			int version = manifest.version();
			String base = config.baseUrl();
			byte[] manifestBytes = ModsyncJson.write(manifest);
			byte[] patchBytes = ModsyncJson.write(release.patch());
			PackChannel channel = new PackChannel(
				ModsyncJson.FORMAT,
				definition.pack(),
				definition.displayName(),
				definition.loader(),
				definition.minecraft(),
				definition.loaderVersion(),
				version,
				definition.hostList(),
				keys.fingerprint(),
				PackUrls.page(base, definition.pack()),
				manifest.created(),
				definition.upstream(),
				definition.upstreamUrl()
			);
			byte[] channelBytes = ModsyncJson.write(channel);

			log.accept("uploading release " + version);
			putSigned(dl, base, PackUrls.manifest(base, definition.pack(), version), manifestBytes, keys);
			putSigned(dl, base, PackUrls.patch(base, definition.pack(), version), patchBytes, keys);

			// the public key beside the channel lets the pack page show its fingerprint;
			// clients never trust it from here, they pin it from the server's handshake
			dl.putFile("packs/" + definition.pack() + "/key.txt", (keys.publicKey() + "\n").getBytes(StandardCharsets.US_ASCII), "text/plain; charset=utf-8");
			putSigned(dl, base, PackUrls.channel(base, definition.pack()), channelBytes, keys);

			Path dir = releaseDir(version);

			Files.createDirectories(dir);
			Files.write(dir.resolve("manifest.json"), manifestBytes);
			Files.write(dir.resolve("patch.json"), patchBytes);
			Files.write(dir.resolve("channel.json"), channelBytes);

			List<String> lines = describe(release.patch());

			lines.add(0, "uploaded " + uploads.size() + " new files; " + (scan.files().size() - uploads.size()) + " already hosted or linked");

			return Report.ok("published release " + version + " of " + definition.pack() + " (" + release.patch().opList().size() + " changes, " + megabytes(release.patch().downloadBytes()) + ")", lines);
		} catch (IOException | RuntimeException e) {
			return Report.fail("publish failed: " + e.getMessage());
		}
	}

	/**
	 * Lists the published releases, newest first.
	 *
	 * @return the outcome; one line per release
	 */
	public Report history() {
		try {
			List<Integer> versions = releaseNumbers();
			List<String> lines = new ArrayList<>();

			for (int i = versions.size() - 1; i >= 0; i--) {
				int version = versions.get(i);
				Path file = releaseDir(version).resolve("patch.json");

				if (!Files.isRegularFile(file)) {
					lines.add("v" + version);

					continue;
				}

				PackPatch patch = ModsyncJson.readPatch(Files.readAllBytes(file));
				int adds = 0;
				int replaces = 0;
				int deletes = 0;

				for (PatchOp op : patch.opList()) {
					switch (op.op()) {
						case PatchOp.ADD -> adds++;
						case PatchOp.REPLACE -> replaces++;
						case PatchOp.DELETE -> deletes++;
						default -> {
						}
					}
				}

				String notes = patch.notes() == null || patch.notes().isBlank()
					? ""
					: ": " + patch.notes();

				lines.add("v" + version + " " + patch.created() + " +" + adds + " ~" + replaces + " -" + deletes + " " + megabytes(patch.downloadBytes()) + notes);
			}

			return Report.ok(versions.isEmpty() ? "no releases yet" : versions.size() + " releases", lines);
		} catch (IOException | FormatException e) {
			return Report.fail("history failed: " + e.getMessage());
		}
	}

	/**
	 * Fetches the newest build of a Modrinth project for this pack's loader and game
	 * version into the client tree's {@code mods/}, replacing any other build of the
	 * same project already there.
	 *
	 * @param slug    project slug or id
	 * @param version a version number or id, or null for the newest
	 * @param log     progress
	 * @return the outcome
	 */
	public Report addModrinth(String slug, String version, Consumer<String> log) {
		try {
			PackDefinition definition = definition();
			ModrinthApi modrinth = new ModrinthApi(userAgent);
			List<ModrinthApi.HostedFile> builds = modrinth.versions(slug, definition.loader(), definition.minecraft());

			if (builds.isEmpty()) {
				return Report.fail(slug + " has no build for " + definition.loader() + " " + definition.minecraft());
			}

			ModrinthApi.HostedFile chosen = builds.get(0);

			if (version != null) {
				chosen = null;

				for (ModrinthApi.HostedFile build : builds) {
					if (build.versionNumber().equals(version) || build.versionId().equals(version)) {
						chosen = build;
					}
				}

				if (chosen == null) {
					return Report.fail(slug + " has no build " + version + " for " + definition.loader() + " " + definition.minecraft());
				}
			}

			Path mods = clientTree().resolve("mods");
			Map<String, Path> existing = jarsByHash(mods);
			Map<String, ModrinthApi.HostedFile> known = existing.isEmpty()
				? Map.of()
				: modrinth.lookup(existing.keySet());
			List<String> lines = new ArrayList<>();
			Set<String> projectsAfter = new LinkedHashSet<>();

			for (Map.Entry<String, Path> entry : existing.entrySet()) {
				ModrinthApi.HostedFile file = known.get(entry.getKey());

				if (file == null) {
					continue;
				}

				if (entry.getKey().equals(chosen.sha512())) {
					return Report.ok(chosen.filename() + " is already in the pack");
				}

				if (file.projectId().equals(chosen.projectId())) {
					Files.delete(entry.getValue());
					lines.add("removed " + PackPaths.relative(clientTree(), entry.getValue()));
				} else {
					projectsAfter.add(file.projectId());
				}
			}

			String path = "mods/" + chosen.filename();

			PackPaths.validate(path);
			log.accept("downloading " + chosen.filename());

			Path target = PackPaths.confine(clientTree(), path);

			modrinth.download(chosen, target);

			if (!Hashes.sha512(target).equals(chosen.sha512())) {
				Files.delete(target);

				return Report.fail("the download of " + chosen.filename() + " does not match Modrinth's hash");
			}

			lines.add("added " + path + " (" + chosen.versionNumber() + ")");
			projectsAfter.add(chosen.projectId());

			for (String required : chosen.requires()) {
				if (!projectsAfter.contains(required)) {
					lines.add("requires Modrinth project " + required + ", which is not in the pack; add it with modsync add modrinth " + required);
				}
			}

			return Report.ok("added " + chosen.filename(), lines);
		} catch (IOException | RuntimeException e) {
			return Report.fail("add failed: " + e.getMessage());
		}
	}

	/**
	 * Downloads any public https file into the client tree.
	 *
	 * @param url  the file
	 * @param path pack path to put it at, or null for {@code mods/<file name>}
	 * @param log  progress
	 * @return the outcome
	 */
	public Report addUrl(String url, String path, Consumer<String> log) {
		try {
			definition();

			URI uri = URI.create(url);

			if (!"https".equals(uri.getScheme()) || uri.getHost() == null) {
				return Report.fail("only https URLs: " + url);
			}

			for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
				if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress() || address.isAnyLocalAddress() || address.isMulticastAddress()) {
					return Report.fail(uri.getHost() + " is not a public address");
				}
			}

			String target = path;

			if (target == null || target.isBlank()) {
				String name = uri.getPath().substring(uri.getPath().lastIndexOf('/') + 1);

				target = "mods/" + java.net.URLDecoder.decode(name, StandardCharsets.UTF_8);
			}

			PackPaths.validate(target);
			log.accept("downloading " + url);
			new Http(userAgent).download(url, PackPaths.confine(clientTree(), target), MAX_URL_DOWNLOAD);

			return Report.ok("added " + target);
		} catch (IOException | IllegalArgumentException e) {
			return Report.fail("add failed: " + e.getMessage());
		}
	}

	/**
	 * Removes a file or folder from the client tree.
	 *
	 * @param path pack path
	 * @return the outcome
	 */
	public Report remove(String path) {
		try {
			Path target = clientTree().resolve(path).normalize();

			if (!target.startsWith(clientTree()) || target.equals(clientTree())) {
				return Report.fail("not inside the client tree: " + path);
			}

			if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
				return Report.fail("no such file in the client tree: " + path);
			}

			int count = deleteTree(target);

			return Report.ok("removed " + path + (count > 1 ? " (" + count + " files)" : ""));
		} catch (IOException e) {
			return Report.fail("remove failed: " + e.getMessage());
		}
	}

	/**
	 * Puts the client tree back to an earlier release and publishes that as a new
	 * release, so versions only ever count up and every client moves forward to it.
	 *
	 * @param version the release to go back to
	 * @param log     progress
	 * @return the outcome
	 */
	public Report revert(int version, Consumer<String> log) {
		try {
			PackManifest target = release(version);
			PackManifest current = latest().orElseThrow(() -> new IOException("nothing published yet"));
			Path tree = clientTree();
			Http http = new Http(userAgent);
			ServerConfig config = config();
			String blobs = config.baseUrl() + "/blobs/";
			HashCache hashes = HashCache.load(null);
			Set<String> wanted = new LinkedHashSet<>();

			for (ManifestFile file : target.fileList()) {
				wanted.add(file.path());

				Path local = PackPaths.confine(tree, file.path());

				if (file.sha512().equals(hashes.hash(file.path(), local))) {
					continue;
				}

				log.accept("fetching " + file.path());

				IOException last = null;
				boolean fetched = false;

				for (String url : file.sources()) {
					try {
						String bearer = url.startsWith(blobs)
							? config.uploadToken()
							: null;

						http.download(url, local, file.size() + 1, bearer);

						if (Hashes.sha512(local).equals(file.sha512())) {
							fetched = true;

							break;
						}

						last = new IOException("hash mismatch from " + url);
					} catch (IOException e) {
						last = e;
					}
				}

				if (!fetched) {
					throw new IOException(file.path() + ": " + (last == null ? "no source" : last.getMessage()));
				}
			}

			for (ManifestFile file : current.fileList()) {
				if (!wanted.contains(file.path())) {
					Files.deleteIfExists(PackPaths.confine(tree, file.path()));
				}
			}

			return publish("Quay lại bản " + version, true, log);
		} catch (IOException e) {
			return Report.fail("revert failed: " + e.getMessage());
		}
	}

	/**
	 * Changes what the gate does.
	 *
	 * @param mode {@code off}, {@code warn} or {@code enforce}
	 * @return the outcome
	 */
	public Report setGate(String mode) {
		ServerConfig.Gate gate;

		try {
			gate = ServerConfig.Gate.valueOf(mode.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			return Report.fail("the gate is off, warn or enforce");
		}

		try {
			writeConfig(config().withGate(gate));

			return Report.ok("gate is now " + gate.name().toLowerCase(Locale.ROOT));
		} catch (IOException e) {
			return Report.fail("cannot write server.json: " + e.getMessage());
		}
	}

	/**
	 * Writes a command's outcome to {@code report.json}.
	 *
	 * @param command the command line as typed
	 * @param report  its outcome
	 */
	public void writeReport(String command, Report report) {
		JsonObject json = new JsonObject();

		json.addProperty("command", command);
		json.addProperty("ok", report.ok());
		json.addProperty("summary", report.summary());
		json.add("lines", ModsyncJson.gson().toJsonTree(report.lines()));
		json.addProperty("at", Instant.now().toString());

		try {
			Files.createDirectories(root);
			Files.writeString(root.resolve("report.json"), ModsyncJson.gson().toJson(json) + "\n", StandardCharsets.UTF_8);
		} catch (IOException ignored) {
			// the report is a convenience; the command's own output already said it
		}
	}

	private ReleaseBuilder.Scan scan(PackDefinition definition, Consumer<String> log) throws IOException {
		log.accept("hashing the client tree");

		HashCache hashes = HashCache.load(root.resolve("cache").resolve("hashes.tsv"));
		ReleaseBuilder.Scan scan = ReleaseBuilder.scan(clientTree(), definition, hashes);

		hashes.save();
		log.accept(scan.files().size() + " files, " + megabytes(scan.totalBytes()));

		return scan;
	}

	// reuse what the last release linked, ask Modrinth about the rest, and upload whatever is left
	private void resolveSources(List<LocalFile> files, PackManifest previous, ServerConfig config, Map<String, List<String>> urls, Map<String, LocalFile> uploads, Consumer<String> log) throws IOException {
		String base = config.baseUrl();

		if (previous != null) {
			for (ManifestFile file : previous.fileList()) {
				urls.put(file.sha512(), file.sources());
			}
		}

		Map<String, LocalFile> unresolved = new LinkedHashMap<>();

		for (LocalFile file : files) {
			if (!urls.containsKey(file.sha512())) {
				unresolved.putIfAbsent(file.sha512(), file);
			}
		}

		if (config.useModrinth() && !unresolved.isEmpty()) {
			log.accept("asking Modrinth about " + unresolved.size() + " files");

			Map<String, ModrinthApi.HostedFile> hosted = new ModrinthApi(userAgent).lookup(unresolved.keySet());

			for (Map.Entry<String, ModrinthApi.HostedFile> entry : hosted.entrySet()) {
				urls.put(entry.getKey(), List.of(entry.getValue().url()));
				unresolved.remove(entry.getKey());
			}

			log.accept(hosted.size() + " found on Modrinth");
		}

		for (LocalFile file : unresolved.values()) {
			urls.put(file.sha512(), List.of(PackUrls.blob(base, file.sha512())));
			uploads.put(file.sha512(), file);
		}
	}

	private void upload(DlClient dl, Map<String, LocalFile> uploads, Consumer<String> log) throws IOException {
		int index = 0;

		for (LocalFile file : uploads.values()) {
			index++;

			if (dl.hasBlob(file.sha512())) {
				continue;
			}

			log.accept("uploading " + index + "/" + uploads.size() + ": " + file.path() + " (" + megabytes(file.size()) + ")");
			dl.putBlob(file.sha512(), file.file());
		}
	}

	private static void putSigned(DlClient dl, String base, String url, byte[] data, PackKeys keys) throws IOException {
		String path = PackUrls.pathOf(base, url);

		dl.putFile(path, data, "application/json; charset=utf-8");
		dl.putFile(path + ".sig", (keys.sign(data) + "\n").getBytes(StandardCharsets.US_ASCII), "text/plain; charset=utf-8");
	}

	private static List<String> describe(PackPatch patch) {
		List<String> lines = new ArrayList<>();

		for (PatchOp op : patch.opList()) {
			switch (op.op()) {
				case PatchOp.ADD -> lines.add("+ " + op.path() + " (" + op.policy() + ", " + megabytes(op.size()) + ")");
				case PatchOp.REPLACE -> lines.add("~ " + op.path() + " (" + op.policy() + ", " + megabytes(op.size()) + ")");
				case PatchOp.DELETE -> lines.add("- " + op.path());
				case PatchOp.OPTION -> lines.add(op.value() == null
					? "option " + op.key() + " no longer enforced"
					: "option " + op.key() + " = " + op.value());
				default -> lines.add(op.op());
			}
		}

		return lines;
	}

	private int importDirectory(Path source, Path tree, Map<String, String> skipped, Consumer<String> log) throws IOException {
		Path base = findPackRoot(source);
		List<Path> files;

		try (Stream<Path> walk = Files.walk(base)) {
			files = walk.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).sorted().toList();
		}

		int copied = 0;

		for (Path file : files) {
			String relative = PackPaths.relative(base, file);
			String reason = importRefusal(relative);

			if (reason != null) {
				skipped.put(relative, reason);

				continue;
			}

			Path target = PackPaths.confine(tree, relative);

			Files.createDirectories(target.getParent());
			Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
			copied++;

			if (copied % 100 == 0) {
				log.accept("copied " + copied + " files");
			}
		}

		return copied;
	}

	private int importZip(Path source, Path tree, Map<String, String> skipped, Consumer<String> log) throws IOException {
		int copied = 0;

		try (ZipFile zip = new ZipFile(source.toFile(), StandardCharsets.UTF_8)) {
			List<? extends ZipEntry> entries = zip.stream().toList();
			String prefix = zipPackRoot(entries);

			for (ZipEntry entry : entries) {
				if (entry.isDirectory() || !entry.getName().startsWith(prefix)) {
					continue;
				}

				String relative = entry.getName().substring(prefix.length());
				String reason = importRefusal(relative);

				if (reason != null) {
					skipped.put(relative, reason);

					continue;
				}

				// confine() refuses ../ and absolute names, which is what stops a zip slip
				Path target = PackPaths.confine(tree, relative);

				Files.createDirectories(target.getParent());

				try (InputStream input = zip.getInputStream(entry)) {
					Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
				}

				copied++;

				if (copied % 100 == 0) {
					log.accept("copied " + copied + " files");
				}
			}
		}

		return copied;
	}

	private static String importRefusal(String relative) {
		String[] segments = relative.split("/");
		String first = segments[0].toLowerCase(Locale.ROOT);

		if (IMPORT_SKIP_ROOTS.contains(first)) {
			return "player or launcher data";
		}

		if (segments.length == 1 && (IMPORT_SKIP_FILES.contains(first) || first.endsWith(".log"))) {
			return "player or launcher data";
		}

		try {
			PackPaths.validate(relative);
		} catch (FormatException e) {
			return e.getMessage();
		}

		return null;
	}

	// an install is often wrapped: .minecraft/, minecraft/, overrides/, or a launcher's instance folder
	private static Path findPackRoot(Path source) throws IOException {
		if (Files.isDirectory(source.resolve("mods"))) {
			return source;
		}

		try (Stream<Path> walk = Files.walk(source, 3)) {
			Optional<Path> mods = walk
				.filter(path -> path.getFileName() != null && path.getFileName().toString().equals("mods") && Files.isDirectory(path))
				.min(Comparator.comparingInt(Path::getNameCount));

			if (mods.isPresent()) {
				return mods.get().getParent();
			}
		}

		throw new IOException("no mods/ folder in " + source);
	}

	private static String zipPackRoot(List<? extends ZipEntry> entries) throws IOException {
		String best = null;

		for (ZipEntry entry : entries) {
			String name = entry.getName();
			int index = name.startsWith("mods/") ? 0 : name.indexOf("/mods/");

			if (index < 0) {
				continue;
			}

			String prefix = index == 0
				? ""
				: name.substring(0, index + 1);

			if (best == null || prefix.length() < best.length()) {
				best = prefix;
			}
		}

		if (best == null) {
			throw new IOException("no mods/ folder in the zip");
		}

		return best;
	}

	private Map<String, Path> jarsByHash(Path mods) throws IOException {
		Map<String, Path> jars = new LinkedHashMap<>();

		if (!Files.isDirectory(mods)) {
			return jars;
		}

		try (Stream<Path> list = Files.list(mods)) {
			for (Path jar : list.filter(path -> path.toString().endsWith(".jar")).toList()) {
				jars.put(Hashes.sha512(jar), jar);
			}
		}

		return jars;
	}

	private List<Integer> releaseNumbers() throws IOException {
		Path releases = root.resolve("releases");
		List<Integer> numbers = new ArrayList<>();

		if (!Files.isDirectory(releases)) {
			return numbers;
		}

		try (Stream<Path> list = Files.list(releases)) {
			for (Path dir : list.toList()) {
				String name = dir.getFileName().toString();

				if (name.matches("[0-9]+") && Files.isRegularFile(dir.resolve("manifest.json"))) {
					numbers.add(Integer.parseInt(name));
				}
			}
		}

		numbers.sort(Integer::compare);

		return numbers;
	}

	private Path releaseDir(int version) {
		return root.resolve("releases").resolve(Integer.toString(version));
	}

	private void writeConfig(ServerConfig config) throws IOException {
		Path file = root.resolve("server.json");

		Files.write(file, ModsyncJson.write(config));

		try {
			Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
		} catch (UnsupportedOperationException ignored) {
			// not POSIX
		}
	}

	private static boolean hasFiles(Path dir) throws IOException {
		if (!Files.isDirectory(dir)) {
			return false;
		}

		try (Stream<Path> walk = Files.walk(dir)) {
			return walk.anyMatch(Files::isRegularFile);
		}
	}

	private static int deleteTree(Path target) throws IOException {
		if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
			return 0;
		}

		int count = 0;

		try (Stream<Path> walk = Files.walk(target)) {
			for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
				if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
					count++;
				}

				Files.delete(path);
			}
		}

		return count;
	}

	static String megabytes(long bytes) {
		if (bytes < 1024 * 1024) {
			return Math.max(1, bytes / 1024) + " KB";
		}

		return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
	}
}
