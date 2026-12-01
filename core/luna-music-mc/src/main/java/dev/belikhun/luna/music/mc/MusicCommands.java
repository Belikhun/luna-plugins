package dev.belikhun.luna.music.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.belikhun.luna.music.api.lyrics.LyricView;
import dev.belikhun.luna.music.api.source.LocalLibrary;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * {@code /music}. Command words are English, as every other luna command is;
 * what the player reads back is Vietnamese, from messages.yml.
 *
 * Registered before the server starts, when there is no runtime yet, so every
 * command reads the runtime through a supplier and says "not ready" while it is
 * missing. Admin verbs are filtered out of a player's suggestions entirely,
 * since a command one cannot run is noise in the tab list.
 */
public final class MusicCommands {
	private static final List<String> ROOTS = List.of("music");

	private final Supplier<MusicRuntime> runtime;

	public MusicCommands(Supplier<MusicRuntime> runtime) {
		this.runtime = runtime;
	}

	public void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		for (String root : ROOTS) {
			dispatcher.register(build(root));
		}
	}

	private LiteralArgumentBuilder<CommandSourceStack> build(String root) {
		return Commands.literal(root)
			.executes(context -> run(context, rt -> {
				ServerPlayer player = context.getSource().getPlayer();

				if (player == null) {
					rt.actions().help(context.getSource());
					return;
				}

				rt.menu().open(player);
			}))
			.then(Commands.literal("help")
				.executes(context -> run(context, rt -> rt.actions().help(context.getSource()))))
			.then(Commands.literal("play")
				.executes(context -> run(context, rt -> rt.actions().help(context.getSource())))
				.then(Commands.argument("track", StringArgumentType.greedyString())
					.suggests(this::suggestLibrary)
					.executes(context -> run(context, rt -> rt.actions().play(
						context.getSource(),
						StringArgumentType.getString(context, "track"),
						false
					)))))
			.then(Commands.literal("search")
				.then(Commands.argument("query", StringArgumentType.greedyString())
					.executes(context -> run(context, rt -> rt.actions().search(
						context.getSource(),
						StringArgumentType.getString(context, "query")
					)))))
			.then(Commands.literal("library")
				.executes(context -> run(context, rt -> rt.actions().library(context.getSource()))))
			.then(Commands.literal("skip")
				.executes(context -> run(context, rt -> rt.actions().skip(context.getSource()))))
			.then(Commands.literal("queue")
				.executes(context -> run(context, rt -> rt.actions().queue(context.getSource()))))
			.then(Commands.literal("remove")
				.then(Commands.argument("position", IntegerArgumentType.integer(1))
					.executes(context -> run(context, rt -> rt.actions().remove(
						context.getSource(),
						IntegerArgumentType.getInteger(context, "position")
					)))))
			.then(Commands.literal("on")
				.executes(context -> run(context, rt -> rt.actions().listen(context.getSource(), true))))
			.then(Commands.literal("off")
				.executes(context -> run(context, rt -> rt.actions().listen(context.getSource(), false))))
			.then(Commands.literal("lyrics")
				.executes(context -> run(context, rt -> rt.actions().lyrics(context.getSource(), null)))
				.then(Commands.literal("on")
					.executes(context -> run(context, rt -> rt.actions().lyrics(context.getSource(), true))))
				.then(Commands.literal("off")
					.executes(context -> run(context, rt -> rt.actions().lyrics(context.getSource(), false))))
				.then(Commands.literal("resync")
					.executes(context -> run(context, rt -> rt.actions().lyricsResync(context.getSource()))))
				.then(Commands.literal("offset")
					.then(Commands.argument("seconds", DoubleArgumentType.doubleArg(-60, 60))
						.executes(context -> run(context, rt -> rt.actions().lyricsOffset(
							context.getSource(),
							DoubleArgumentType.getDouble(context, "seconds")
						)))))
				.then(Commands.literal("fov")
					.executes(context -> run(context, rt -> rt.actions().lyricsFov(context.getSource(), null)))
					.then(Commands.literal("auto")
						.executes(context -> run(context, rt -> rt.actions().lyricsFov(context.getSource(), 0))))
					.then(Commands.argument("degrees", IntegerArgumentType.integer(LyricView.MIN_FOV, LyricView.MAX_FOV))
						.executes(context -> run(context, rt -> rt.actions().lyricsFov(
							context.getSource(),
							IntegerArgumentType.getInteger(context, "degrees")
						))))))
			.then(Commands.literal("auth")
				.executes(context -> run(context, rt -> rt.actions().lyricsAuth(context.getSource()))))
			.then(Commands.literal("like")
				.executes(context -> run(context, rt -> rt.actions().like(context.getSource(), true))))
			.then(Commands.literal("unlike")
				.executes(context -> run(context, rt -> rt.actions().like(context.getSource(), false))))
			.then(Commands.literal("favorites")
				.executes(context -> run(context, rt -> rt.actions().showList(context.getSource(), true)))
				.then(Commands.literal("play")
					.then(Commands.argument("entry", StringArgumentType.word())
						.executes(context -> run(context, rt -> rt.actions().playEntry(
							context.getSource(),
							true,
							StringArgumentType.getString(context, "entry")
						)))))
				.then(Commands.literal("remove")
					.then(Commands.argument("entry", StringArgumentType.word())
						.executes(context -> run(context, rt -> rt.actions().removeFavorite(
							context.getSource(),
							StringArgumentType.getString(context, "entry")
						))))))
			.then(Commands.literal("history")
				.executes(context -> run(context, rt -> rt.actions().showList(context.getSource(), false)))
				.then(Commands.literal("play")
					.then(Commands.argument("entry", StringArgumentType.word())
						.executes(context -> run(context, rt -> rt.actions().playEntry(
							context.getSource(),
							false,
							StringArgumentType.getString(context, "entry")
						)))))
				.then(Commands.literal("like")
					.then(Commands.argument("entry", StringArgumentType.word())
						.executes(context -> run(context, rt -> rt.actions().likeFromHistory(
							context.getSource(),
							StringArgumentType.getString(context, "entry")
						))))))
			.then(Commands.literal("autoplay")
				.executes(context -> run(context, rt -> rt.actions().autoplay(context.getSource(), null)))
				.then(Commands.literal("on")
					.executes(context -> run(context, rt -> rt.actions().autoplay(context.getSource(), true))))
				.then(Commands.literal("off")
					.executes(context -> run(context, rt -> rt.actions().autoplay(context.getSource(), false)))))
			.then(Commands.literal("playnext")
				.requires(this::isAdmin)
				.then(Commands.argument("track", StringArgumentType.greedyString())
					.suggests(this::suggestLibrary)
					.executes(context -> run(context, rt -> rt.actions().play(
						context.getSource(),
						StringArgumentType.getString(context, "track"),
						true
					)))))
			.then(Commands.literal("pause")
				.requires(this::isAdmin)
				.executes(context -> run(context, rt -> rt.actions().pause(context.getSource(), true))))
			.then(Commands.literal("resume")
				.requires(this::isAdmin)
				.executes(context -> run(context, rt -> rt.actions().pause(context.getSource(), false))))
			.then(Commands.literal("stop")
				.requires(this::isAdmin)
				.executes(context -> run(context, rt -> rt.actions().stop(context.getSource()))))
			.then(Commands.literal("volume")
				.requires(this::isAdmin)
				.then(Commands.argument("percent", IntegerArgumentType.integer(0, 200))
					.executes(context -> run(context, rt -> rt.actions().volume(
						context.getSource(),
						IntegerArgumentType.getInteger(context, "percent")
					)))))
			.then(Commands.literal("reload")
				.requires(this::isAdmin)
				.executes(context -> run(context, rt -> rt.actions().reload(context.getSource()))));
	}

	private boolean isAdmin(CommandSourceStack source) {
		MusicRuntime current = runtime.get();

		if (current == null) {
			return source.hasPermission(2);
		}

		return current.isAdmin(source);
	}

	private int run(CommandContext<CommandSourceStack> context, Consumer<MusicRuntime> action) {
		MusicRuntime current = runtime.get();

		if (current == null) {
			context.getSource().sendSystemMessage(Component.literal("Luna Music chưa sẵn sàng."));
			return 0;
		}

		action.accept(current);
		return 1;
	}

	private CompletableFuture<Suggestions> suggestLibrary(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
		MusicRuntime current = runtime.get();

		if (current == null) {
			return Suggestions.empty();
		}

		List<String> options = new ArrayList<>();

		for (String name : current.engine().library().names()) {
			// a name with spaces is still one argument: the argument is greedy
			options.add(LocalLibrary.PREFIX + name);
		}

		return SharedSuggestionProvider.suggest(options, builder);
	}
}
