package dev.belikhun.luna.modsync.api.client;

import dev.belikhun.luna.modsync.api.apply.Journal;
import dev.belikhun.luna.modsync.api.apply.Patcher;
import dev.belikhun.luna.modsync.api.crypto.PackKeys;
import dev.belikhun.luna.modsync.api.format.ClientState;
import dev.belikhun.luna.modsync.api.format.FormatException;
import dev.belikhun.luna.modsync.api.format.ManifestFile;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import dev.belikhun.luna.modsync.api.format.PackChannel;
import dev.belikhun.luna.modsync.api.format.PackManifest;
import dev.belikhun.luna.modsync.api.launch.LaunchCommand;
import dev.belikhun.luna.modsync.api.net.Downloader;
import dev.belikhun.luna.modsync.api.net.PackUrls;
import dev.belikhun.luna.modsync.api.paths.PackPaths;
import dev.belikhun.luna.modsync.api.plan.HashCache;
import dev.belikhun.luna.modsync.api.plan.UpdatePlan;
import dev.belikhun.luna.modsync.api.plan.UpdatePlanner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The client's side: what pack this game directory belongs to, whether a server's
 * release is newer, and getting there. The mod supplies the screens; everything that
 * decides or touches files is here.
 */
public final class PackClient {
	/** How a handshake compares to what this game directory has. */
	public enum Verdict {
		/** Already on the server's release. */
		UP_TO_DATE,

		/** Same pack, an older release: update. */
		UPDATE,

		/** No pack yet: ask the player before installing this one. */
		ADOPT,

		/** This directory belongs to another pack. */
		FOREIGN_PACK,

		/** Same pack id, a different signing key: refuse. */
		KEY_MISMATCH,

		/** This directory is ahead of the server: let the server decide, join as is. */
		AHEAD
	}

	/**
	 * Everything downloaded and verified, ready to hand to the Patcher.
	 *
	 * @param manifest the release
	 * @param plan     what changes
	 * @param next     the state once applied
	 */
	public record Prepared(PackManifest manifest, UpdatePlan plan, ClientState next) {
	}

	private static final int MAX_DOCUMENT = 32 << 20;
	private static final String STATE_FILE = "state.json";

	private final Path gameDir;
	private final Path stateDir;
	private final String loader;
	private final String minecraft;
	private final String userAgent;
	private final String downloadKey;
	private final Path selfJar;

	/**
	 * @param gameDir   the game directory
	 * @param loader    the running loader's id
	 * @param minecraft the running game version
	 * @param userAgent sent with every request
	 */
	public PackClient(Path gameDir, String loader, String minecraft, String userAgent) {
		this(gameDir, loader, minecraft, userAgent, null, null);
	}

	/**
	 * @param gameDir     the game directory
	 * @param loader      the running loader's id
	 * @param minecraft   the running game version
	 * @param userAgent   sent with every request
	 * @param downloadKey the file host's download key, sent to the pack's host only; null for none
	 * @param selfJar     the running mod's jar, so an update that ships the mod removes this copy; null for none
	 */
	public PackClient(Path gameDir, String loader, String minecraft, String userAgent, String downloadKey, Path selfJar) {
		this.downloadKey = downloadKey;
		this.selfJar = selfJar;
		this.gameDir = gameDir.toAbsolutePath().normalize();
		this.stateDir = this.gameDir.resolve(PackPaths.STATE_DIR);
		this.loader = loader;
		this.minecraft = minecraft;
		this.userAgent = userAgent;
	}

	/**
	 * @return modsync's state directory in this game directory
	 */
	public Path stateDir() {
		return stateDir;
	}

	/**
	 * The pack this directory belongs to.
	 *
	 * @return the state, empty when none (or when the file is unreadable)
	 */
	public Optional<ClientState> state() {
		Path file = stateDir.resolve(STATE_FILE);

		if (!Files.isRegularFile(file)) {
			return Optional.empty();
		}

		try {
			return Optional.of(ModsyncJson.readState(Files.readAllBytes(file)));
		} catch (IOException | FormatException e) {
			return Optional.empty();
		}
	}

	/**
	 * Compares a server's handshake with this directory.
	 *
	 * @param hello the handshake
	 * @return what to do
	 */
	public Verdict judge(Hello hello) {
		Optional<ClientState> current = state();

		if (current.isEmpty()) {
			return Verdict.ADOPT;
		}

		ClientState state = current.get();

		if (!state.pack().equals(hello.pack())) {
			return Verdict.FOREIGN_PACK;
		}

		if (!state.publicKey().equals(hello.publicKey())) {
			return Verdict.KEY_MISMATCH;
		}

		if (state.version() == hello.version()) {
			return Verdict.UP_TO_DATE;
		}

		return state.version() < hello.version()
			? Verdict.UPDATE
			: Verdict.AHEAD;
	}

	/**
	 * The state a first install starts from, pinning the server's key. Nothing is
	 * written until the install is applied.
	 *
	 * @param hello the handshake
	 * @return a state at release 0
	 */
	public ClientState adopt(Hello hello) {
		return new ClientState(ModsyncJson.FORMAT, hello.pack(), hello.name(), 0, hello.base(), hello.publicKey(), hello.hostList(), Instant.now().toString());
	}

	/**
	 * Whether joining an address should check for an update first.
	 *
	 * @param state the pack
	 * @param host  the address being joined
	 * @return true when the pack is played there
	 */
	public static boolean playsOn(ClientState state, String host) {
		String wanted = normaliseHost(host);

		for (String candidate : state.hostList()) {
			if (normaliseHost(candidate).equals(wanted)) {
				return true;
			}
		}

		return false;
	}

	/**
	 * Fetches and verifies the pack's channel.
	 *
	 * @param state the pack
	 * @return the channel
	 * @throws IOException when it cannot be fetched or its signature does not hold
	 */
	public PackChannel channel(ClientState state) throws IOException {
		String url = PackUrls.channel(state.base(), state.pack());
		byte[] data = fetchSigned(state, url);
		PackChannel channel;

		try {
			channel = ModsyncJson.readChannel(data);
		} catch (FormatException e) {
			throw new IOException("the pack's channel is malformed: " + e.getMessage(), e);
		}

		if (!channel.pack().equals(state.pack())) {
			throw new IOException("the channel names another pack");
		}

		return channel;
	}

	/**
	 * Downloads and verifies a release and stages every file it needs.
	 *
	 * @param state     the pack, possibly a fresh {@link #adopt(Hello)}
	 * @param version   the release to reach
	 * @param hosts     hosts to remember for the next pre-join check
	 * @param listener  download progress
	 * @param cancelled set to stop
	 * @return the prepared update
	 * @throws IOException on any failure, with a message naming it
	 */
	public Prepared prepare(ClientState state, int version, List<String> hosts, Downloader.Listener listener, AtomicBoolean cancelled) throws IOException {
		byte[] data = fetchSigned(state, PackUrls.manifest(state.base(), state.pack(), version));
		PackManifest manifest;

		try {
			manifest = ModsyncJson.readManifest(data);
		} catch (FormatException e) {
			throw new IOException("the release is malformed: " + e.getMessage(), e);
		}

		if (!manifest.pack().equals(state.pack()) || manifest.version() != version) {
			throw new IOException("the release names another pack or version");
		}

		if (!manifest.loader().equals(loader) || !manifest.minecraft().equals(minecraft)) {
			throw new IOException("the pack is for " + manifest.loader() + " " + manifest.minecraft() + ", this game is " + loader + " " + minecraft);
		}

		HashCache hashes = HashCache.load(stateDir.resolve("hashes.tsv"));
		UpdatePlan plan = UpdatePlanner.plan(gameDir, manifest, hashes, selfJar);

		hashes.save();

		if (!plan.place().isEmpty()) {
			downloader(state).stage(plan.place(), stateDir.resolve(Patcher.STAGING), listener, cancelled);
		}

		ClientState next = state.at(version, hosts.isEmpty() ? state.hostList() : hosts, Instant.now().toString());

		return new Prepared(manifest, plan, next);
	}

	/**
	 * Records a release that needed no file changes.
	 *
	 * @param prepared the update, whose plan is empty
	 * @throws IOException when the state cannot be written
	 */
	public void commitWithoutRestart(Prepared prepared) throws IOException {
		if (prepared.plan().needsRestart()) {
			throw new IllegalStateException("this update changes files; hand it to the Patcher");
		}

		writeState(stateDir.resolve(STATE_FILE), prepared.next());
	}

	/**
	 * Writes the journal and starts the Patcher, which waits for this game to exit.
	 * The caller quits the game right after.
	 *
	 * @param prepared the update
	 * @param launch   this game's command line
	 * @param modJar   the mod's own jar (or classes directory, in development)
	 * @throws IOException when the journal or the Patcher cannot be started
	 */
	public void handOff(Prepared prepared, LaunchCommand launch, Path modJar) throws IOException {
		start(journal(prepared, launch), modJar);
	}

	/**
	 * The journal that applies a prepared update, with its state file staged. Nothing
	 * runs it yet; {@link #handOff} writes it and starts the Patcher.
	 *
	 * @param prepared the update
	 * @param launch   this game's command line
	 * @return the journal
	 * @throws IOException when the state cannot be staged
	 */
	public Journal journal(Prepared prepared, LaunchCommand launch) throws IOException {
		List<Journal.Step> steps = new ArrayList<>();
		UpdatePlan plan = prepared.plan();

		for (String path : plan.delete()) {
			steps.add(Journal.Step.delete(path));
		}

		for (ManifestFile file : plan.place()) {
			steps.add(Journal.Step.place(file.sha512(), file.path()));
		}

		for (Map.Entry<String, String> option : plan.options().entrySet()) {
			steps.add(Journal.Step.option(option.getKey(), option.getValue()));
		}

		// the state moves last: a run that dies halfway still reads as the old release,
		// so the next join plans again from what is really on disk
		Path stagedState = stateDir.resolve(Patcher.STAGING).resolve(STATE_FILE);

		Files.createDirectories(stagedState.getParent());
		writeState(stagedState, prepared.next());
		steps.add(Journal.Step.place(STATE_FILE, PackPaths.STATE_DIR + "/" + STATE_FILE));

		return new Journal(ProcessHandle.current().pid(), prepared.manifest().version(), steps, launch.directory(), launch.args());
	}

	/**
	 * A journal a previous run left unfinished.
	 *
	 * @return the journal, if there is one
	 */
	public Optional<Journal> pending() {
		Path file = stateDir.resolve(Patcher.JOURNAL);

		if (!Files.isRegularFile(file)) {
			return Optional.empty();
		}

		try {
			return Optional.of(Journal.read(file));
		} catch (IOException e) {
			return Optional.empty();
		}
	}

	/**
	 * Why the last apply failed, if it did.
	 *
	 * @return the reason
	 */
	public Optional<String> lastFailure() {
		try {
			Path file = stateDir.resolve(Patcher.FAILED);

			return Files.isRegularFile(file)
				? Optional.of(Files.readString(file, StandardCharsets.UTF_8).trim())
				: Optional.empty();
		} catch (IOException e) {
			return Optional.empty();
		}
	}

	/**
	 * Starts the Patcher again for an unfinished journal, waiting for this game.
	 *
	 * @param journal the unfinished journal
	 * @param launch  this game's command line
	 * @param modJar  the mod's jar
	 * @throws IOException when it cannot be started
	 */
	public void resume(Journal journal, LaunchCommand launch, Path modJar) throws IOException {
		start(journal.relaunching(ProcessHandle.current().pid(), launch.directory(), launch.args()), modJar);
	}

	/**
	 * Throws away a prepared or unfinished update.
	 *
	 * @throws IOException when the files cannot be removed
	 */
	public void discard() throws IOException {
		Files.deleteIfExists(stateDir.resolve(Patcher.JOURNAL));
		Files.deleteIfExists(stateDir.resolve(Patcher.DONE));
	}

	private void start(Journal journal, Path modJar) throws IOException {
		journal.write(stateDir.resolve(Patcher.JOURNAL));

		// the update may replace the mod's own jar, and Windows will not replace a jar
		// a running JVM holds, so the Patcher runs from a copy
		String classpath;

		if (Files.isDirectory(modJar)) {
			classpath = modJar.toString();
		} else {
			Path copy = Files.createTempDirectory("luna-modsync").resolve("patcher.jar");

			Files.copy(modJar, copy, StandardCopyOption.REPLACE_EXISTING);
			copy.toFile().deleteOnExit();
			classpath = copy.toString();
		}

		List<String> command = List.of(
			LaunchCommand.javaExecutable(),
			"-Xmx64m",
			"-Djava.awt.headless=true",
			"-cp",
			classpath,
			Patcher.class.getName(),
			gameDir.toString()
		);

		new ProcessBuilder(command)
			.directory(gameDir.toFile())
			.redirectErrorStream(true)
			.redirectOutput(stateDir.resolve("patcher.out").toFile())
			.start();
	}

	private byte[] fetchSigned(ClientState state, String url) throws IOException {
		Downloader downloader = downloader(state);
		byte[] data = downloader.fetch(url, MAX_DOCUMENT);

		if (data == null) {
			throw new IOException("not found: " + url);
		}

		byte[] signature = downloader.fetch(PackUrls.signature(url), 4096);

		if (signature == null || !PackKeys.verify(state.publicKey(), data, new String(signature, StandardCharsets.US_ASCII))) {
			throw new IOException("the signature of " + url + " does not match the pack's key");
		}

		return data;
	}

	private Downloader downloader(ClientState state) {
		String host = Downloader.origin(state.base());
		Map<String, String> bearers = downloadKey == null || downloadKey.isBlank()
			? Map.of()
			: Map.of(host, downloadKey);

		return new Downloader(Set.of(host, PackUrls.MODRINTH_CDN), userAgent, bearers);
	}

	private static void writeState(Path file, ClientState state) throws IOException {
		Files.createDirectories(file.getParent());

		Path temp = file.resolveSibling(file.getFileName() + ".tmp");

		Files.write(temp, ModsyncJson.write(state));
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}

	private static String normaliseHost(String host) {
		String value = host.trim().toLowerCase(Locale.ROOT);
		int colon = value.lastIndexOf(':');

		if (colon > 0 && value.indexOf(':') == colon) {
			value = value.substring(0, colon);
		}

		return value.endsWith(".")
			? value.substring(0, value.length() - 1)
			: value;
	}
}
