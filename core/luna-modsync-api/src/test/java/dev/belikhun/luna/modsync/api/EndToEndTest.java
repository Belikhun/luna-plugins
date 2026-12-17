package dev.belikhun.luna.modsync.api;

import dev.belikhun.luna.modsync.api.apply.Patcher;
import dev.belikhun.luna.modsync.api.client.Hello;
import dev.belikhun.luna.modsync.api.client.PackClient;
import dev.belikhun.luna.modsync.api.format.ClientState;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import dev.belikhun.luna.modsync.api.format.PackChannel;
import dev.belikhun.luna.modsync.api.launch.LaunchCommand;
import dev.belikhun.luna.modsync.api.release.PackDefinition;
import dev.belikhun.luna.modsync.api.server.PackWorkspace;
import dev.belikhun.luna.modsync.api.server.Report;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole loop without a game: import a client install, publish to a stand-in
 * file host, then bring a player's game directory to it through the Patcher.
 */
class EndToEndTest {
	@Test
	void publishesAndUpdatesAClient(@TempDir Path dir) throws IOException {
		try (DlStandIn dl = new DlStandIn()) {
			Path server = dir.resolve("server/modsync");
			PackWorkspace workspace = new PackWorkspace(server, "test");
			List<String> log = new ArrayList<>();

			assertOk(workspace.init("apocalypssia", "Apocalypssia", "forge", "1.20.1", "47.4.21", List.of("Apocalypssia.mc.belikhun.dev")));
			Files.writeString(server.resolve("server.json"), "{\"base\":\"" + dl.base() + "\",\"token\":\"" + DlStandIn.TOKEN + "\",\"gate\":\"enforce\",\"modrinth\":false}");

			// a launcher install of the published pack, wrapped the way a zip often is
			Path zip = dir.resolve("install.zip");

			try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
				entry(out, "Apocalypssia/mods/gun.jar", "gun 1");
				entry(out, "Apocalypssia/mods/zombies.jar", "zombies 1");
				entry(out, "Apocalypssia/config/gun-client.toml", "crosshair=1");
				entry(out, "Apocalypssia/options.txt", "fov:1");
				entry(out, "Apocalypssia/saves/World/level.dat", "world");
				entry(out, "Apocalypssia/minecraftinstance.json", "{}");
				entry(out, "Apocalypssia/../escape.txt", "nope");
			}

			Report imported = workspace.importFrom(zip, false, log::add);

			assertOk(imported);
			assertEquals(3, Files.list(server.resolve("client/mods")).count() + Files.list(server.resolve("client/config")).count());

			Report one = workspace.publish("Bản gốc 4.2.9", false, log::add);

			assertOk(one);
			assertEquals(3, dl.blobUploads);
			assertFalse(workspace.publish("again", false, log::add).ok());

			// a player who installed the pack from their launcher and added the mod
			Path game = dir.resolve("player");

			write(game, "mods/gun.jar", "gun 1");
			write(game, "mods/zombies.jar", "zombies 1");
			write(game, "mods/minimap.jar", "the player's own");
			write(game, "config/gun-client.toml", "crosshair=3");

			PackClient client = new PackClient(game, "forge", "1.20.1", "test", DlStandIn.DOWNLOAD_KEY, null);
			Hello hello = hello(workspace, dl, 1);

			assertEquals(PackClient.Verdict.ADOPT, client.judge(hello));

			PackClient.Prepared first = client.prepare(client.adopt(hello), 1, hello.hostList(), (done, total, path) -> { }, new AtomicBoolean());

			// release 1 is what the launcher installed: nothing to download, nothing to restart for
			assertTrue(first.plan().isEmpty());
			assertEquals(List.of("config/gun-client.toml"), first.plan().kept());
			client.commitWithoutRestart(first);
			assertEquals(PackClient.Verdict.UP_TO_DATE, client.judge(hello));

			// the server moves on: a gun update, zombies gone, a new mod, an enforced option
			write(server.resolve("client"), "mods/gun.jar", "gun 2");
			Files.delete(server.resolve("client/mods/zombies.jar"));
			write(server.resolve("client"), "mods/radio.jar", "radio 1");

			PackDefinition definition = workspace.definition();

			Files.write(server.resolve("pack.json"), ModsyncJson.write(new PackDefinition(definition.pack(), definition.name(), definition.loader(), definition.minecraft(), definition.loaderVersion(), definition.hosts(), definition.rules(), Map.of("pauseOnLostFocus", "false"), "Apocalypssia 4.2.9", null)));
			assertOk(workspace.publish("Cập nhật súng", false, log::add));

			ClientState state = client.state().orElseThrow();
			PackChannel channel = client.channel(state);

			assertEquals(2, channel.latest());
			assertTrue(PackClient.playsOn(state, "apocalypssia.mc.belikhun.dev:25565"));

			Hello next = hello(workspace, dl, 2);

			assertEquals(PackClient.Verdict.UPDATE, client.judge(next));

			PackClient.Prepared second = client.prepare(state, 2, next.hostList(), (done, total, path) -> { }, new AtomicBoolean());

			assertTrue(second.plan().needsRestart());
			client.journal(second, new LaunchCommand(List.of(), null, "test")).write(client.stateDir().resolve(Patcher.JOURNAL));
			assertTrue(Patcher.applyNow(game));

			assertEquals("gun 2", Files.readString(game.resolve("mods/gun.jar")));
			assertEquals("radio 1", Files.readString(game.resolve("mods/radio.jar")));
			assertFalse(Files.exists(game.resolve("mods/zombies.jar")));
			assertEquals("the player's own", Files.readString(game.resolve("mods/minimap.jar")));
			assertEquals("crosshair=3", Files.readString(game.resolve("config/gun-client.toml")));
			assertEquals("pauseOnLostFocus:false", Files.readString(game.resolve("options.txt")).trim());
			assertEquals(2, client.state().orElseThrow().version());
			assertEquals(PackClient.Verdict.UP_TO_DATE, client.judge(next));

			// blobs are closed: a client without the download key cannot fetch any
			PackClient keyless = new PackClient(dir.resolve("keyless"), "forge", "1.20.1", "test");

			Files.createDirectories(dir.resolve("keyless"));

			IOException closed = assertThrows(IOException.class, () -> keyless.prepare(keyless.adopt(next), 2, next.hostList(), (done, total, path) -> { }, new AtomicBoolean()));

			assertTrue(closed.getMessage().contains("404"), closed.getMessage());

			// a tampered manifest on the host is refused
			String manifestPath = "packs/apocalypssia/versions/2/manifest.json";

			dl.files.put(manifestPath, new String(dl.files.get(manifestPath), StandardCharsets.UTF_8).replace("radio", "radi0").getBytes(StandardCharsets.UTF_8));
			assertThrows(IOException.class, () -> client.prepare(client.state().orElseThrow(), 2, List.of(), (done, total, path) -> { }, new AtomicBoolean()));

			// another pack's server, and the same pack with another key, are refused
			assertEquals(PackClient.Verdict.FOREIGN_PACK, client.judge(new Hello("other", "Other", 1, dl.base(), next.publicKey(), null, List.of())));
			assertEquals(PackClient.Verdict.KEY_MISMATCH, client.judge(new Hello("apocalypssia", "A", 3, dl.base(), "AAAA", null, List.of())));

			assertOk(workspace.history());
			assertEquals(2, workspace.history().lines().size());
		}
	}

	static Hello hello(PackWorkspace workspace, DlStandIn dl, int version) throws IOException {
		PackDefinition definition = workspace.definition();

		return new Hello(definition.pack(), definition.name(), version, dl.base(), workspace.keys().publicKey(), null, definition.hostList());
	}

	static void assertOk(Report report) {
		assertTrue(report.ok(), report.summary() + " " + report.lines());
	}

	static void entry(ZipOutputStream out, String name, String content) throws IOException {
		out.putNextEntry(new ZipEntry(name));
		out.write(content.getBytes(StandardCharsets.UTF_8));
		out.closeEntry();
	}

	static void write(Path root, String path, String content) throws IOException {
		Path file = root.resolve(path);

		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}
}
