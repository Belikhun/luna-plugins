package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.music.api.lyrics.LyricView;
import dev.belikhun.luna.music.api.model.LikeResult;
import dev.belikhun.luna.music.api.model.RemoveResult;
import dev.belikhun.luna.music.api.model.RequestResult;
import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.SkipResult;
import dev.belikhun.luna.music.api.model.Track;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;
import dev.belikhun.luna.music.api.source.SourceException;
import dev.belikhun.luna.music.api.store.PlayerTracks;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Everything a player can do, once: the commands and the menu both call these,
 * so a button and its command can never disagree.
 *
 * Every answer arrives asynchronously from the engine and is sent back through
 * {@link MusicRuntime#send}, which hops to the server thread.
 */
public final class MusicActions {
	/** How many queue lines {@code /music queue} prints before "and N more". */
	private static final int QUEUE_LINES = 10;

	private final MusicRuntime runtime;

	public MusicActions(MusicRuntime runtime) {
		this.runtime = runtime;
	}

	private MusicMessages messages() {
		return runtime.messages();
	}

	public void help(CommandSourceStack source) {
		MusicMessages.Args args = MusicMessages.Args.of().mini("server", messages().mini("session.server", null));

		for (String line : messages().miniLines("help", args)) {
			source.sendSystemMessage(messages().render(line));
		}

		for (String line : messages().miniLines("help-more", args)) {
			source.sendSystemMessage(messages().render(line));
		}

		if (runtime.engine().lyricsStoreReady()) {
			for (String line : messages().miniLines("help-lyrics", args)) {
				source.sendSystemMessage(messages().render(line));
			}
		}

		if (runtime.isAdmin(source)) {
			for (String line : messages().miniLines("help-admin", args)) {
				source.sendSystemMessage(messages().render(line));
			}
		}
	}

	public void play(CommandSourceStack source, String input, boolean next) {
		if (!runtime.mayRequest(source)) {
			source.sendSystemMessage(messages().chat("no-permission", null));
			return;
		}

		Requester requester = runtime.requester(source);
		SessionKey key = runtime.contextOf(source);
		source.sendSystemMessage(messages().chat("request.resolving", MusicMessages.Args.of("input", shorten(input, 80))));

		report(source, runtime.engine().request(requester, key, input, next));
	}

	/** Tell the asker how a request went, and warn them when they would not hear it. */
	private void report(CommandSourceStack source, CompletableFuture<RequestResult> pending) {
		pending.whenComplete((result, error) -> {
			if (error != null) {
				runtime.logger().error("Lỗi khi thêm bài.", error);
				runtime.send(source, messages().chat("request.failed", MusicMessages.Args.of("detail", String.valueOf(error.getMessage()))));
				return;
			}

			runtime.send(source, messages().chat(requestKey(result), requestArgs(result)));

			ServerPlayer player = source.getPlayer();

			if (player != null && result.outcome() == RequestResult.Outcome.QUEUED) {
				runtime.server().execute(() -> runtime.warnIfDeaf(player));
			}
		});
	}

	private static String requestKey(RequestResult result) {
		return switch (result.outcome()) {
			case QUEUED -> result.position() == 0 ? "request.playing-now" : "request.queued";
			case NOT_FOUND -> "request.not-found";
			case TOO_LONG -> "request.too-long";
			case LIVE_DISABLED -> "request.live-disabled";
			case PLAYLIST -> "request.playlist";
			case PENDING_LIMIT -> "request.pending-limit";
			case COOLDOWN -> "request.cooldown";
			case DUPLICATE -> "request.duplicate";
			case QUEUE_FULL -> "request.queue-full";
			case FAILED -> "request.failed";
		};
	}

	private MusicMessages.Args requestArgs(RequestResult result) {
		MusicMessages.Args args = MusicMessages.Args.of()
			.mini("session", runtime.sessionLabel(result.session()))
			.text("detail", result.detail())
			.text("seconds", result.detail())
			.text("position", result.position());

		if (result.outcome() == RequestResult.Outcome.TOO_LONG) {
			args.text("max", MusicFormat.words(parseLong(result.detail())));
		} else {
			args.text("max", result.detail());
		}

		if (result.request() != null) {
			args.text("title", result.request().track().title());
		}

		return args;
	}

	public void search(CommandSourceStack source, String query) {
		source.sendSystemMessage(messages().chat("search.searching", MusicMessages.Args.of("query", shorten(query, 80))));

		runtime.engine().search(query).whenComplete((tracks, error) -> {
			if (error != null) {
				Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
				String detail = cause instanceof SourceException ? cause.getMessage() : String.valueOf(cause);
				runtime.send(source, messages().chat("search.failed", MusicMessages.Args.of("detail", detail)));
				return;
			}

			if (tracks.isEmpty()) {
				runtime.send(source, messages().chat("search.empty", MusicMessages.Args.of("query", query)));
				return;
			}

			ServerPlayer viewer = source.getPlayer();

			if (viewer != null) {
				runtime.server().execute(() -> runtime.menu().openSearch(viewer, query, tracks));
				return;
			}

			runtime.send(source, messages().chat("search.header", MusicMessages.Args.of("query", query)));

			int index = 1;

			for (Track track : tracks) {
				String uploader = track.uploader().isBlank() ? "?" : track.uploader();
				String line = messages().mini("search.line", MusicMessages.Args.of()
					.text("index", index++)
					.text("title", shorten(track.title(), 60))
					.text("uploader", shorten(uploader, 30))
					.text("duration", MusicFormat.duration(track))
					.raw("url", track.url()));
				runtime.send(source, messages().render(line));
			}
		});
	}

	public void library(CommandSourceStack source) {
		ServerPlayer viewer = source.getPlayer();

		if (viewer != null) {
			runtime.menu().openLibrary(viewer);
			return;
		}

		List<String> names = runtime.engine().library().names();

		if (names.isEmpty()) {
			source.sendSystemMessage(messages().chat("library.empty", null));
			return;
		}

		source.sendSystemMessage(messages().chat("library.header", null));

		for (String name : names) {
			source.sendSystemMessage(messages().render(messages().mini("library.line", MusicMessages.Args.of().raw("name", name))));
		}
	}

	public void skip(CommandSourceStack source) {
		Requester requester = runtime.requester(source);
		SessionKey key = runtime.contextOf(source);

		runtime.engine().skip(requester, key).whenComplete((result, error) -> {
			if (error != null) {
				runtime.logger().error("Lỗi khi bỏ qua bài.", error);
				return;
			}

			MusicMessages.Args args = MusicMessages.Args.of()
				.mini("session", runtime.sessionLabel(key))
				.text("votes", result.votes())
				.text("required", result.required());

			// SKIPPED is announced to everyone hearing it, the skipper included
			String messageKey = switch (result.outcome()) {
				case NOTHING_PLAYING -> "skip.nothing";
				case ALREADY_VOTED -> "skip.already";
				case NOT_LISTENING -> "skip.not-listening";
				case VOTED -> "skip.voted";
				case SKIPPED -> null;
			};

			if (messageKey != null) {
				runtime.send(source, messages().chat(messageKey, args));
			}
		});
	}

	public void queue(CommandSourceStack source) {
		ServerPlayer viewer = source.getPlayer();

		// the menu is the queue, live; chat is only for the console
		if (viewer != null) {
			runtime.menu().open(viewer);
			return;
		}

		SessionKey key = runtime.contextOf(source);
		Requester requester = runtime.requester(source);
		SessionSnapshot snapshot = runtime.engine().snapshot(key).orElse(null);

		if (snapshot == null || (!snapshot.active() && snapshot.queue().isEmpty())) {
			source.sendSystemMessage(messages().chat("queue.empty", null));
			return;
		}

		long total = 0;

		for (TrackRequest request : snapshot.queue()) {
			total += request.track().durationSeconds();
		}

		source.sendSystemMessage(messages().chat("queue.header", MusicMessages.Args.of()
			.mini("session", runtime.sessionLabel(key))
			.text("count", snapshot.queue().size())
			.text("total", MusicFormat.words(total))));

		if (snapshot.current() != null) {
			String lineKey = switch (snapshot.state()) {
				case LOADING -> "queue.loading";
				case PAUSED -> "queue.paused";
				default -> "queue.now";
			};
			source.sendSystemMessage(messages().plain(lineKey, MusicMessages.Args.of()
				.text("title", snapshot.current().track().title())
				.mini("time", runtime.timeMini(snapshot.elapsedSeconds(), snapshot.current().track()))
				.text("requester", snapshot.current().requester().name())));
		}

		List<TrackRequest> queue = snapshot.queue();

		for (int index = 0; index < Math.min(QUEUE_LINES, queue.size()); index++) {
			TrackRequest request = queue.get(index);
			boolean removable = requester.admin() || request.requestedBy(requester);
			source.sendSystemMessage(messages().plain(removable ? "queue.own-line" : "queue.line", MusicMessages.Args.of()
				.text("position", index + 1)
				.text("title", shorten(request.track().title(), 60))
				.text("duration", MusicFormat.duration(request.track()))
				.text("requester", request.requester().name())));
		}

		if (queue.size() > QUEUE_LINES) {
			source.sendSystemMessage(messages().plain("queue.more", MusicMessages.Args.of("count", queue.size() - QUEUE_LINES)));
		}
	}

	public void remove(CommandSourceStack source, int position) {
		Requester requester = runtime.requester(source);
		SessionKey key = runtime.contextOf(source);

		runtime.engine().remove(requester, key, position).whenComplete((result, error) -> {
			if (error != null) {
				runtime.logger().error("Lỗi khi xoá bài.", error);
				return;
			}

			String messageKey = switch (result.outcome()) {
				case REMOVED -> "remove.removed";
				case NOT_FOUND -> "remove.not-found";
				case NOT_YOURS -> "remove.not-yours";
			};
			MusicMessages.Args args = result.request() == null
				? null
				: MusicMessages.Args.of("title", result.request().track().title());
			runtime.send(source, messages().chat(messageKey, args));
		});
	}

	public void listen(CommandSourceStack source, boolean listening) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		boolean changed = runtime.engine().setListening(player.getUUID(), listening);

		if (!changed) {
			source.sendSystemMessage(messages().chat(listening ? "listen.already-on" : "listen.already-off", null));
			return;
		}

		source.sendSystemMessage(messages().chat(listening ? "listen.on" : "listen.off", null));

		if (listening) {
			runtime.warnIfDeaf(player);
		}
	}

	/**
	 * Switch the in-world lyrics and particles for the player.
	 *
	 * @param visible null to flip whatever it is now
	 */
	public void lyrics(CommandSourceStack source, Boolean visible) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		boolean wanted = visible != null ? visible : !runtime.engine().lyricsVisible(player.getUUID());
		runtime.engine().setLyricsVisible(player.getUUID(), wanted);

		if (!wanted) {
			runtime.clearLyrics(player.getUUID());
		}

		source.sendSystemMessage(messages().chat(wanted ? "lyrics.on" : "lyrics.off", null));
	}

	/** Shift the playing track's lyrics by a number of seconds, for everyone hearing it. */
	public void lyricsOffset(CommandSourceStack source, double seconds) {
		SessionKey key = runtime.contextOf(source);
		Requester requester = runtime.requester(source);
		SessionSnapshot snapshot = runtime.engine().snapshot(key).orElse(null);
		boolean own = snapshot != null && snapshot.current() != null && snapshot.current().requestedBy(requester);

		if (!requester.admin() && !own) {
			source.sendSystemMessage(messages().chat("no-permission", null));
			return;
		}

		runtime.engine().lyricsOffset(key, Math.round(seconds * 1000)).whenComplete((done, error) -> {
			boolean ok = error == null && Boolean.TRUE.equals(done);
			runtime.send(source, messages().chat(ok ? "lyrics.offset" : "lyrics.none", MusicMessages.Args.of("seconds", seconds)));
		});
	}

	/**
	 * Tell the in-world lyrics what the player's field of view is, since their
	 * client never does; lines are then kept inside it.
	 *
	 * @param degrees the game's FOV setting; 0 to go back to the server's default, null to only say what is in use
	 */
	public void lyricsFov(CommandSourceStack source, Integer degrees) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		int assumed = runtime.stageSettings().fov();

		if (degrees == null) {
			int own = runtime.engine().lyricsFov(player.getUUID());
			MusicMessages.Args args = MusicMessages.Args.of("fov", own > 0 ? own : assumed)
				.text("min", LyricView.MIN_FOV)
				.text("max", LyricView.MAX_FOV);
			source.sendSystemMessage(messages().chat("lyrics.fov-current", args));
			return;
		}

		runtime.engine().setLyricsFov(player.getUUID(), degrees);
		source.sendSystemMessage(messages().chat(
			degrees > 0 ? "lyrics.fov" : "lyrics.fov-auto",
			MusicMessages.Args.of("fov", degrees > 0 ? degrees : assumed)
		));
	}

	// ----- the lyrics store -----

	/** Whether a player may sign in to the lyrics editor and file songs with it; says why not. */
	private boolean mayEditLyrics(CommandSourceStack source) {
		if (source.getPlayer() == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return false;
		}

		if (!runtime.engine().lyricsStoreReady()) {
			source.sendSystemMessage(messages().chat("lyrics.store-off", null));
			return false;
		}

		if (runtime.engine().config().lunaLyricsAdminsOnly() && !runtime.requester(source).admin()) {
			source.sendSystemMessage(messages().chat("no-permission", null));
			return false;
		}

		return true;
	}

	/** Hand the player a one-time link that signs them in to the lyrics editor as their Minecraft account. */
	public void lyricsAuth(CommandSourceStack source) {
		if (!mayEditLyrics(source)) {
			return;
		}

		ServerPlayer player = source.getPlayer();

		runtime.engine().lyricsLogin(player.getUUID(), player.getGameProfile().getName()).whenComplete((code, error) -> {
			if (error != null) {
				runtime.logger().warn("Không lấy được mã đăng nhập Luna Lyrics: " + error);
				runtime.send(source, messages().chat("lyrics.store-failed", null));
				return;
			}

			runtime.send(source, messages().chat("lyrics.auth", MusicMessages.Args.of()
				.text("code", code.code())
				.raw("url", code.url())
				.text("minutes", Math.max(1, code.expiresInSeconds() / 60))));
		});
	}

	/**
	 * File what the player hears with the lyrics store, audio included, and
	 * hand them a link that opens it in the editor already signed in.
	 */
	public void lyricsResync(CommandSourceStack source) {
		if (!mayEditLyrics(source)) {
			return;
		}

		ServerPlayer player = source.getPlayer();
		String name = player.getGameProfile().getName();
		source.sendSystemMessage(messages().chat("lyrics.resync-sending", null));

		runtime.engine().lyricsResync(player.getUUID(), name)
			.thenCombine(runtime.engine().lyricsLogin(player.getUUID(), name), (filed, code) -> {
				if (filed.isEmpty()) {
					return messages().chat("lyrics.resync-nothing", null);
				}

				// the code signs in and the editor opens on the song in one click
				String path = java.net.URI.create(filed.get().url()).getRawPath();
				String url = code.url() + "&next=" + java.net.URLEncoder.encode(path, java.nio.charset.StandardCharsets.UTF_8);
				return messages().chat("lyrics.resync", MusicMessages.Args.of().raw("url", url));
			})
			.whenComplete((message, error) -> {
				if (error != null) {
					runtime.logger().warn("Không gửi được bài hát lên Luna Lyrics: " + error);
					runtime.send(source, messages().chat("lyrics.store-failed", null));
					return;
				}

				runtime.send(source, message);
			});
	}

	// ----- likes, favorites, history -----

	/** Like (or unlike) what the player hears now. */
	public void like(CommandSourceStack source, boolean like) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		runtime.engine().like(player.getUUID(), like).whenComplete((result, error) -> {
			if (error != null) {
				runtime.logger().error("Lỗi khi thích bài.", error);
				return;
			}

			// a fresh like is announced to everyone hearing the song, the liker included
			if (result.outcome() != LikeResult.Outcome.LIKED) {
				runtime.send(source, likeMessage(result));
			}
		});
	}

	private net.minecraft.network.chat.Component likeMessage(LikeResult result) {
		String key = switch (result.outcome()) {
			case LIKED -> "like.liked";
			case ALREADY_LIKED -> "like.already";
			case UNLIKED -> "like.unliked";
			case NOT_LIKED -> "like.not-liked";
			case FULL -> "like.full";
			case NOTHING_PLAYING -> "like.nothing";
		};
		MusicMessages.Args args = MusicMessages.Args.of()
			.text("title", result.track() == null ? "" : result.track().title())
			.text("max", runtime.engine().favoritesLimit());
		return messages().chat(key, args);
	}

	/** Open the player's favorites or history. */
	public void showList(CommandSourceStack source, boolean favorites) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		runtime.menu().openList(player, favorites);
	}

	/** Queue an entry of the player's favorites or history again. */
	public void playEntry(CommandSourceStack source, boolean favorites, String target) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		if (!runtime.mayRequest(source)) {
			source.sendSystemMessage(messages().chat("no-permission", null));
			return;
		}

		PlayerTracks.Entry entry = runtime.engine().findEntry(player.getUUID(), favorites, target);

		if (entry == null) {
			source.sendSystemMessage(messages().chat(favorites ? "favorites.not-found" : "history.not-found", null));
			return;
		}

		Requester requester = runtime.requester(source);
		SessionKey key = runtime.contextOf(source);
		report(source, runtime.engine().request(requester, key, entry.track(), false));
	}

	public void removeFavorite(CommandSourceStack source, String target) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		PlayerTracks.Entry entry = runtime.engine().findEntry(player.getUUID(), true, target);

		if (entry == null || runtime.engine().unfavorite(player.getUUID(), entry.track().key()) == null) {
			source.sendSystemMessage(messages().chat("favorites.not-found", null));
			return;
		}

		source.sendSystemMessage(messages().chat("favorites.removed", MusicMessages.Args.of("title", entry.track().title())));
	}

	/** Like a track from the player's history. */
	public void likeFromHistory(CommandSourceStack source, String target) {
		ServerPlayer player = source.getPlayer();

		if (player == null) {
			source.sendSystemMessage(messages().chat("players-only", null));
			return;
		}

		PlayerTracks.Entry entry = runtime.engine().findEntry(player.getUUID(), false, target);

		if (entry == null) {
			source.sendSystemMessage(messages().chat("history.not-found", null));
			return;
		}

		source.sendSystemMessage(likeMessage(runtime.engine().like(player.getUUID(), entry.track())));
	}

	/** "5 phút trước" and the like. */
	String ago(Instant at) {
		long minutes = Math.max(0, Duration.between(at, Instant.now()).toMinutes());

		if (minutes < 1) {
			return messages().mini("ago.now", null);
		}

		if (minutes < 60) {
			return messages().mini("ago.minutes", MusicMessages.Args.of("n", minutes));
		}

		if (minutes < 60 * 24) {
			return messages().mini("ago.hours", MusicMessages.Args.of("n", minutes / 60));
		}

		return messages().mini("ago.days", MusicMessages.Args.of("n", minutes / (60 * 24)));
	}

	// ----- autoplay -----

	/** Whether this source may switch autoplay for a session: admins for the radio, anyone in a group for theirs. */
	public boolean mayToggleAutoplay(CommandSourceStack source, SessionKey key) {
		return runtime.isAdmin(source) || !key.isServer();
	}

	/**
	 * @param enabled null to say what it is now
	 */
	public void autoplay(CommandSourceStack source, Boolean enabled) {
		SessionKey key = runtime.contextOf(source);
		MusicMessages.Args args = MusicMessages.Args.of().mini("session", runtime.sessionLabel(key));

		if (!runtime.engine().config().autoplayEnabled()) {
			source.sendSystemMessage(messages().chat("autoplay.disabled", null));
			return;
		}

		if (enabled == null) {
			boolean on = runtime.engine().autoplay(key);
			source.sendSystemMessage(messages().chat(on ? "autoplay.status-on" : "autoplay.status-off", args));
			return;
		}

		if (!mayToggleAutoplay(source, key)) {
			source.sendSystemMessage(messages().chat("autoplay.not-allowed", args));
			return;
		}

		runtime.engine().setAutoplay(key, enabled).whenComplete((changed, error) ->
			runtime.send(source, messages().chat(enabled ? "autoplay.on" : "autoplay.off", args)));
	}

	public void pause(CommandSourceStack source, boolean paused) {
		SessionKey key = runtime.contextOf(source);
		MusicMessages.Args args = MusicMessages.Args.of().mini("session", runtime.sessionLabel(key));

		runtime.engine().pause(key, paused).whenComplete((done, error) -> {
			boolean ok = error == null && Boolean.TRUE.equals(done);
			runtime.send(source, messages().chat(ok ? (paused ? "admin.paused" : "admin.resumed") : "admin.nothing", args));
		});
	}

	public void stop(CommandSourceStack source) {
		SessionKey key = runtime.contextOf(source);
		MusicMessages.Args args = MusicMessages.Args.of().mini("session", runtime.sessionLabel(key));

		runtime.engine().stop(runtime.requester(source), key).whenComplete((done, error) -> {
			boolean ok = error == null && Boolean.TRUE.equals(done);
			runtime.send(source, messages().chat(ok ? "admin.stopped" : "admin.nothing", args));
		});
	}

	public void volume(CommandSourceStack source, int percent) {
		SessionKey key = runtime.contextOf(source);
		MusicMessages.Args args = MusicMessages.Args.of()
			.mini("session", runtime.sessionLabel(key))
			.text("volume", percent);

		runtime.engine().volume(key, percent).whenComplete((done, error) ->
			runtime.send(source, messages().chat("admin.volume", args)));
	}

	public void reload(CommandSourceStack source) {
		runtime.reload();
		source.sendSystemMessage(messages().chat("admin.reloaded", null));
	}

	static String shorten(String value, int max) {
		if (value == null) {
			return "";
		}

		return value.length() <= max ? value : value.substring(0, max - 1) + "…";
	}

	private static long parseLong(String value) {
		try {
			return Long.parseLong(value);
		} catch (NumberFormatException exception) {
			return 0;
		}
	}
}
