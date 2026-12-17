package dev.belikhun.luna.modsync.forge.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import dev.belikhun.luna.modsync.api.server.PackWorkspace;
import dev.belikhun.luna.modsync.api.server.Report;
import dev.belikhun.luna.modsync.forge.LunaModsyncForgeMod;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@code /modsync}: authoring the pack from the server console (where luna and its
 * agents type) or as an operator. Every command also writes its outcome to
 * {@code modsync/report.json}. Output is English, like the rest of the console.
 *
 * <pre>
 * modsync                              what the gate does now
 * modsync init &lt;pack&gt; &lt;host&gt; [name]    create the pack
 * modsync import &lt;path&gt;                fill an empty client tree from a client install
 * modsync reimport &lt;path&gt;              the same, clearing the tree first
 * modsync add modrinth &lt;slug&gt; [version]
 * modsync add url &lt;url&gt;                 into mods/
 * modsync add file &lt;path&gt; &lt;url&gt;         anywhere in the tree
 * modsync remove &lt;path&gt;
 * modsync status                       what the next release would change
 * modsync publish [notes]              release it
 * modsync republish [notes]            release even with no changes
 * modsync history
 * modsync revert &lt;version&gt;
 * modsync gate &lt;off|warn|enforce&gt;
 * modsync reload
 * </pre>
 */
final class ModsyncCommands {
	private static final int SHOWN_LINES = 15;
	private static final long PROGRESS_EVERY_MS = 1_000;

	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "luna-modsync-command");

		thread.setDaemon(true);

		return thread;
	});
	private static final AtomicBoolean BUSY = new AtomicBoolean();

	private ModsyncCommands() {
	}

	static void register(CommandDispatcher<CommandSourceStack> dispatcher, ServerSide side) {
		LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("modsync")
			.requires(source -> source.hasPermission(3))
			.executes(context -> {
				reply(context.getSource(), "modsync " + LunaModsyncForgeMod.version() + ": " + side.reload(), true);

				return 1;
			});

		root.then(Commands.literal("reload").executes(context -> {
			reply(context.getSource(), side.reload(), true);

			return 1;
		}));

		root.then(Commands.literal("init")
			.then(Commands.argument("pack", StringArgumentType.word())
				.then(Commands.argument("host", StringArgumentType.string())
					.executes(context -> init(context, side, null))
					.then(Commands.argument("name", StringArgumentType.greedyString())
						.executes(context -> init(context, side, StringArgumentType.getString(context, "name")))))));

		root.then(Commands.literal("import")
			.then(Commands.argument("path", StringArgumentType.greedyString())
				.executes(context -> run(context, side, "import", false, (workspace, log) -> workspace.importFrom(path(context), false, log)))));

		root.then(Commands.literal("reimport")
			.then(Commands.argument("path", StringArgumentType.greedyString())
				.executes(context -> run(context, side, "reimport", false, (workspace, log) -> workspace.importFrom(path(context), true, log)))));

		root.then(Commands.literal("add")
			.then(Commands.literal("modrinth")
				.then(Commands.argument("slug", StringArgumentType.word())
					.executes(context -> run(context, side, "add modrinth", false, (workspace, log) -> workspace.addModrinth(StringArgumentType.getString(context, "slug"), null, log)))
					.then(Commands.argument("version", StringArgumentType.greedyString())
						.executes(context -> run(context, side, "add modrinth", false, (workspace, log) -> workspace.addModrinth(StringArgumentType.getString(context, "slug"), StringArgumentType.getString(context, "version"), log))))))
			.then(Commands.literal("url")
				.then(Commands.argument("url", StringArgumentType.greedyString())
					.executes(context -> run(context, side, "add url", false, (workspace, log) -> workspace.addUrl(StringArgumentType.getString(context, "url"), null, log)))))
			.then(Commands.literal("file")
				.then(Commands.argument("path", StringArgumentType.string())
					.then(Commands.argument("url", StringArgumentType.greedyString())
						.executes(context -> run(context, side, "add file", false, (workspace, log) -> workspace.addUrl(StringArgumentType.getString(context, "url"), StringArgumentType.getString(context, "path"), log)))))));

		root.then(Commands.literal("remove")
			.then(Commands.argument("path", StringArgumentType.greedyString())
				.executes(context -> run(context, side, "remove", false, (workspace, log) -> workspace.remove(StringArgumentType.getString(context, "path"))))));

		root.then(Commands.literal("status")
			.executes(context -> run(context, side, "status", false, (workspace, log) -> workspace.status(log))));

		root.then(Commands.literal("publish")
			.executes(context -> run(context, side, "publish", true, (workspace, log) -> workspace.publish("", false, log)))
			.then(Commands.argument("notes", StringArgumentType.greedyString())
				.executes(context -> run(context, side, "publish", true, (workspace, log) -> workspace.publish(StringArgumentType.getString(context, "notes"), false, log)))));

		root.then(Commands.literal("republish")
			.executes(context -> run(context, side, "republish", true, (workspace, log) -> workspace.publish("", true, log)))
			.then(Commands.argument("notes", StringArgumentType.greedyString())
				.executes(context -> run(context, side, "republish", true, (workspace, log) -> workspace.publish(StringArgumentType.getString(context, "notes"), true, log)))));

		root.then(Commands.literal("history")
			.executes(context -> run(context, side, "history", false, (workspace, log) -> workspace.history())));

		root.then(Commands.literal("revert")
			.then(Commands.argument("version", IntegerArgumentType.integer(1))
				.executes(context -> run(context, side, "revert", true, (workspace, log) -> workspace.revert(IntegerArgumentType.getInteger(context, "version"), log)))));

		root.then(Commands.literal("gate")
			.then(Commands.argument("mode", StringArgumentType.word())
				.suggests((context, builder) -> {
					builder.suggest("off");
					builder.suggest("warn");
					builder.suggest("enforce");

					return builder.buildFuture();
				})
				.executes(context -> run(context, side, "gate", true, (workspace, log) -> workspace.setGate(StringArgumentType.getString(context, "mode"))))));

		dispatcher.register(root);
	}

	private static int init(CommandContext<CommandSourceStack> context, ServerSide side, String name) {
		String pack = StringArgumentType.getString(context, "pack");
		String host = StringArgumentType.getString(context, "host");
		String display = name == null
			? pack
			: name;

		return run(context, side, "init", true, (workspace, log) -> workspace.init(
			pack,
			display,
			LunaModsyncForgeMod.LOADER,
			LunaModsyncForgeMod.minecraft(),
			LunaModsyncForgeMod.loaderVersion(),
			List.of(host)
		));
	}

	private interface Job {
		Report run(PackWorkspace workspace, Consumer<String> log);
	}

	private static int run(CommandContext<CommandSourceStack> context, ServerSide side, String name, boolean reloads, Job job) {
		CommandSourceStack source = context.getSource();
		String input = context.getInput();

		if (!BUSY.compareAndSet(false, true)) {
			source.sendFailure(Component.literal("another modsync command is still running"));

			return 0;
		}

		MinecraftServer server = source.getServer();
		long[] lastProgress = {0};
		Consumer<String> log = line -> {
			LunaModsyncForgeMod.LOGGER.info("modsync {}: {}", name, line);

			long now = System.currentTimeMillis();

			// the console already has the log line; a player gets the gist, not a flood
			if (source.getEntity() != null && now - lastProgress[0] >= PROGRESS_EVERY_MS) {
				lastProgress[0] = now;
				server.execute(() -> reply(source, line, false));
			}
		};

		WORKER.execute(() -> {
			Report report;

			try {
				report = job.run(side.workspace(), log);
			} catch (RuntimeException e) {
				LunaModsyncForgeMod.LOGGER.error("modsync {} failed", name, e);
				report = Report.fail(name + " failed: " + e);
			} finally {
				BUSY.set(false);
			}

			side.workspace().writeReport(input, report);

			String gateLine = reloads
				? side.reload()
				: null;
			Report done = report;

			server.execute(() -> {
				show(source, done);

				if (gateLine != null) {
					reply(source, gateLine, false);
				}
			});
		});

		return 1;
	}

	private static Path path(CommandContext<CommandSourceStack> context) {
		String value = StringArgumentType.getString(context, "path").trim();

		if (value.length() > 1 && value.startsWith("\"") && value.endsWith("\"")) {
			value = value.substring(1, value.length() - 1);
		}

		Path path = Path.of(value);

		return path.isAbsolute()
			? path
			: FMLPaths.GAMEDIR.get().resolve(path).normalize();
	}

	private static void show(CommandSourceStack source, Report report) {
		Function<String, Component> styled = text -> Component.literal(text).withStyle(report.ok() ? ChatFormatting.GREEN : ChatFormatting.RED);

		if (report.ok()) {
			source.sendSuccess(() -> styled.apply(report.summary()), true);
		} else {
			source.sendFailure(styled.apply(report.summary()));
		}

		for (String line : report.head(SHOWN_LINES)) {
			source.sendSuccess(() -> Component.literal("  " + line).withStyle(ChatFormatting.GRAY), false);
		}
	}

	private static void reply(CommandSourceStack source, String text, boolean broadcast) {
		source.sendSuccess(() -> Component.literal(text), broadcast);
	}
}
