package dev.belikhun.luna.music.api;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.music.api.audio.PcmDecoder;
import dev.belikhun.luna.music.api.cache.AudioCache;
import dev.belikhun.luna.music.api.lyrics.LyricsService;
import dev.belikhun.luna.music.api.lyrics.LunaLyricsClient;
import dev.belikhun.luna.music.api.model.LikeResult;
import dev.belikhun.luna.music.api.model.RemoveResult;
import dev.belikhun.luna.music.api.model.RequestResult;
import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.SkipResult;
import dev.belikhun.luna.music.api.model.Track;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.FramePump;
import dev.belikhun.luna.music.api.session.MusicSession;
import dev.belikhun.luna.music.api.session.Playback;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;
import dev.belikhun.luna.music.api.session.SkipVote;
import dev.belikhun.luna.music.api.source.LocalLibrary;
import dev.belikhun.luna.music.api.source.Recommender;
import dev.belikhun.luna.music.api.source.SourceException;
import dev.belikhun.luna.music.api.source.TrackResolver;
import dev.belikhun.luna.music.api.source.YtDlp;
import dev.belikhun.luna.music.api.store.PlayerTracks;
import dev.belikhun.luna.music.api.store.ListenerPrefs;
import dev.belikhun.luna.music.api.store.RequestLog;
import dev.belikhun.luna.music.api.store.ViewPrefs;
import dev.belikhun.luna.music.api.voice.SessionChannel;
import dev.belikhun.luna.music.api.voice.VoiceStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The music player for one server: every session, the sources, the cache and
 * the clock, behind calls a platform's commands make.
 *
 * Built as a small actor. One control thread owns every decision about what a
 * session plays; anything slow (yt-dlp, a download, ffmpeg warming up) runs on
 * the worker pool and reports back to the control thread with the playback
 * token it was started for, and the pump only reads. Nothing is ever locked
 * around a process call, and a skip racing a track's natural end resolves by
 * token instead of advancing the queue twice.
 *
 * Who hears what: a player hears their voice group's session while it plays
 * anything, otherwise the server radio, and nothing while they have music
 * switched off. Two streams never overlap for one listener.
 */
public final class MusicEngine implements AutoCloseable {
	/** How long a fresh decoder may take to produce its first frames. loudnorm alone buffers about 3 s. */
	private static final long PRIME_TIMEOUT_MILLIS = 15_000;

	/** How many recently started tracks autoplay steers clear of, per session. */
	private static final int RECENT_TRACKS = 50;

	private final LunaLogger logger;
	private final MusicListener events;
	private final ScheduledExecutorService control;
	private final ExecutorService work;
	private final Map<SessionKey, MusicSession> sessions = new ConcurrentHashMap<>();
	private final Map<UUID, String> online = new ConcurrentHashMap<>();
	private final Map<String, Long> lastRequestAt = new HashMap<>();
	private final AtomicLong tokens = new AtomicLong();
	private final ListenerPrefs prefs;
	private final ListenerPrefs lyricsPrefs;
	private final ViewPrefs viewPrefs;
	private final LyricsService lyrics;
	private final RequestLog history;
	private final PlayerTracks favorites;
	private final PlayerTracks heard;
	private final FramePump pump;

	private volatile MusicConfig config;
	private volatile TrackResolver resolver;
	private volatile LocalLibrary library;
	private volatile YtDlp ytDlp;
	private volatile AudioCache cache;
	private volatile Recommender recommender;
	private volatile VoicechatServerApi voice;
	private long refreshCount;

	/**
	 * @param dataDirectory where the listener preferences and the request history are kept
	 */
	public MusicEngine(LunaLogger logger, MusicConfig config, Path dataDirectory, MusicListener events) {
		this.logger = logger;
		this.events = events;
		this.control = Executors.newSingleThreadScheduledExecutor(threads("luna-music-control"));
		this.work = Executors.newFixedThreadPool(3, threads("luna-music-work"));
		this.prefs = new ListenerPrefs(dataDirectory.resolve("listeners.json"), config.listeningByDefault());
		this.lyricsPrefs = new ListenerPrefs(dataDirectory.resolve("lyrics.json"), config.lyricsByDefault());
		this.viewPrefs = new ViewPrefs(dataDirectory.resolve("view.json"));
		this.lyrics = new LyricsService(logger, config, work);
		this.lyrics.captions(track -> ytDlp.autoCaptionUrl(track.url()));
		this.history = new RequestLog(dataDirectory.resolve("history.ndjson"));
		this.favorites = new PlayerTracks(dataDirectory.resolve("favorites"), config.favoritesMax());
		this.heard = new PlayerTracks(dataDirectory.resolve("history"), config.historyMax());
		apply(config);
		this.pump = new FramePump(sessions::values, this::onPlaybackEnded, config.maxLiveSeconds());
		this.control.scheduleWithFixedDelay(this::guarded, 1, 1, TimeUnit.SECONDS);
	}

	private void apply(MusicConfig next) {
		this.config = next;
		this.ytDlp = new YtDlp(next);
		this.library = new LocalLibrary(next);
		this.resolver = new TrackResolver(ytDlp, library, next.preferSongs());
		this.cache = new AudioCache(next, ytDlp, work);
		this.recommender = new Recommender(ytDlp);
		this.favorites.limit(next.favoritesMax());
		this.heard.limit(next.historyMax());
		this.prefs.listeningByDefault(next.listeningByDefault());
		this.lyricsPrefs.listeningByDefault(next.lyricsByDefault());
		this.lyrics.config(next);
	}

	/** Swap in a new config. Playing tracks keep going; the live-stream cap applies from the next start. */
	public void reload(MusicConfig next) {
		control.execute(() -> {
			apply(next);
			refresh();
		});
	}

	public MusicConfig config() {
		return config;
	}

	public LocalLibrary library() {
		return library;
	}

	// ----- the platform's view of the world -----

	public void voiceStarted(VoicechatServerApi api) {
		control.execute(() -> {
			voice = api;

			for (MusicSession session : sessions.values()) {
				openChannel(session);
			}

			refresh();
		});
	}

	public void voiceStopped() {
		control.execute(() -> {
			voice = null;

			for (MusicSession session : sessions.values()) {
				closeChannel(session);
			}
		});
	}

	public void playerJoined(UUID player, String name) {
		online.put(player, name);
		control.execute(this::refresh);
	}

	public void playerLeft(UUID player) {
		online.remove(player);
		control.execute(this::refresh);
	}

	/** Group membership or a player's voice state changed; recompute who hears what. */
	public void voiceChanged() {
		control.execute(this::refresh);
	}

	public void groupRemoved(UUID group) {
		control.execute(() -> {
			MusicSession session = sessions.get(SessionKey.group(group));

			if (session != null) {
				drop(session);
			}

			refresh();
		});
	}

	/** The session a player's requests and votes go to: their voice group's, else the radio. */
	public SessionKey contextOf(UUID player) {
		VoicechatServerApi api = voice;

		if (player == null || api == null) {
			return SessionKey.SERVER;
		}

		VoicechatConnection connection = api.getConnectionOf(player);
		Group group = connection == null ? null : connection.getGroup();
		return group == null ? SessionKey.SERVER : SessionKey.group(group.getId());
	}

	public VoiceStatus voiceStatus(UUID player) {
		VoicechatServerApi api = voice;

		if (api == null) {
			return VoiceStatus.NO_SERVER;
		}

		VoicechatConnection connection = api.getConnectionOf(player);

		if (connection == null) {
			return VoiceStatus.NOT_CONNECTED;
		}

		if (!connection.isInstalled()) {
			return VoiceStatus.NOT_INSTALLED;
		}

		if (!connection.isConnected()) {
			return VoiceStatus.NOT_CONNECTED;
		}

		if (connection.isDisabled()) {
			return VoiceStatus.DISABLED;
		}

		return VoiceStatus.OK;
	}

	public boolean listening(UUID player) {
		return prefs.listening(player);
	}

	/** @return whether it changed */
	public boolean setListening(UUID player, boolean listening) {
		boolean changed = prefs.setListening(player, listening);

		if (changed) {
			control.execute(this::refresh);
		}

		return changed;
	}

	/** Whether a player wants the in-world lyrics and particles. */
	public boolean lyricsVisible(UUID player) {
		return lyricsPrefs.listening(player);
	}

	/** @return whether it changed */
	public boolean setLyricsVisible(UUID player, boolean visible) {
		return lyricsPrefs.setListening(player, visible);
	}

	/** The field of view a player said their game is set to, in degrees; 0 when they never did. */
	public int lyricsFov(UUID player) {
		return viewPrefs.fov(player);
	}

	/**
	 * @param degrees the player's FOV; 0 forgets it
	 * @return whether it changed
	 */
	public boolean setLyricsFov(UUID player, int degrees) {
		return viewPrefs.setFov(player, degrees);
	}

	/**
	 * Shift the playing track's lyrics, for an upload whose timing is off.
	 *
	 * @return whether a track with lyrics is playing to shift
	 */
	public CompletableFuture<Boolean> lyricsOffset(SessionKey key, long offsetMillis) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessions.get(key);
			Playback playback = session == null ? null : session.playback();

			if (playback == null || playback.lyrics() == null) {
				return false;
			}

			playback.lyricsOffsetMillis(offsetMillis);
			return true;
		}, control);
	}

	/** Whether the server's lyrics store is set up for login codes and filing songs. */
	public boolean lyricsStoreReady() {
		return LunaLyricsClient.writes(config);
	}

	/** A one-time sign-in code for the lyrics editor, for a player. */
	public CompletableFuture<LunaLyricsClient.LoginCode> lyricsLogin(UUID player, String name) {
		return CompletableFuture.supplyAsync(() -> {
			try {
				return lyrics.luna().loginCode(config, player, name);
			} catch (IOException exception) {
				throw new CompletionException(exception);
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new CompletionException(exception);
			}
		}, work);
	}

	/**
	 * File what a player hears with the lyrics store, for its timing to be fixed
	 * by hand: the track, the lyrics being shown and the audio from the cache.
	 *
	 * @return the filed song, or empty when nothing that can be filed is playing
	 */
	public CompletableFuture<Optional<LunaLyricsClient.Filed>> lyricsResync(UUID player, String name) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessionOf(player);
			Playback playback = session == null ? null : session.playback();
			return playback == null || playback.request().track().live() ? null : playback;
		}, control).thenApplyAsync(playback -> {
			if (playback == null) {
				return Optional.<LunaLyricsClient.Filed>empty();
			}

			Track track = playback.request().track();

			try {
				Path audio = track.local() ? Path.of(track.url()) : cache.fetch(track).join();
				LunaLyricsClient.Filed filed = lyrics.luna().submit(config, track, playback.lyrics(), audio, name);
				// what the editor publishes should be asked for on the next play
				lyrics.forget(track);
				return Optional.of(filed);
			} catch (IOException exception) {
				throw new CompletionException(exception);
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new CompletionException(exception);
			}
		}, work);
	}

	// ----- reading -----

	public Optional<SessionSnapshot> snapshot(SessionKey key) {
		MusicSession session = sessions.get(key);
		return session == null ? Optional.empty() : Optional.of(session.snapshot(config.skipRatio()));
	}

	public List<SessionSnapshot> snapshots() {
		List<SessionSnapshot> all = new ArrayList<>();

		for (MusicSession session : sessions.values()) {
			all.add(session.snapshot(config.skipRatio()));
		}

		return all;
	}

	/** The session a listener hears now, if any. */
	public Optional<SessionSnapshot> heardBy(UUID player) {
		for (MusicSession session : sessions.values()) {
			if (session.listeners().contains(player)) {
				return Optional.of(session.snapshot(config.skipRatio()));
			}
		}

		return Optional.empty();
	}

	/** A label for a session nobody has created yet: the group's name, or null for the radio. */
	public String labelOf(SessionKey key) {
		MusicSession session = sessions.get(key);

		if (session != null) {
			return session.label();
		}

		return groupName(key);
	}

	// ----- requests -----

	public CompletableFuture<List<Track>> search(String query) {
		return CompletableFuture.supplyAsync(() -> {
			try {
				return resolver.search(query, config.searchResults());
			} catch (SourceException exception) {
				throw new CompletionException(exception);
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new CompletionException(exception);
			}
		}, work);
	}

	/** Queue whatever the input names in the requester's own session. */
	public CompletableFuture<RequestResult> request(Requester requester, String input) {
		return request(requester, contextFor(requester), input, false);
	}

	/**
	 * @param next put it ahead of the queue; admins only, the caller checks
	 */
	public CompletableFuture<RequestResult> request(Requester requester, SessionKey key, String input, boolean next) {
		return CompletableFuture
			.supplyAsync(() -> precheck(requester, key), control)
			.thenCompose(refused -> {
				if (refused != null) {
					return CompletableFuture.completedFuture(refused);
				}

				return CompletableFuture
					.supplyAsync(() -> resolve(input), work)
					.handleAsync((track, error) -> {
						if (error != null) {
							return failure(key, error);
						}

						return enqueue(requester, key, track, next);
					}, control);
			});
	}

	/**
	 * Queue a track already described, such as a favorite: no lookup, the same
	 * limits as any request.
	 */
	public CompletableFuture<RequestResult> request(Requester requester, SessionKey key, Track track, boolean next) {
		return CompletableFuture.supplyAsync(() -> {
			RequestResult refused = precheck(requester, key);

			if (refused != null) {
				return refused;
			}

			return enqueue(requester, key, track, next);
		}, control);
	}

	private SessionKey contextFor(Requester requester) {
		return requester.isConsole() ? SessionKey.SERVER : contextOf(requester.id());
	}

	private RequestResult precheck(Requester requester, SessionKey key) {
		if (requester.admin()) {
			return null;
		}

		long now = System.currentTimeMillis();
		Long last = lastRequestAt.get(requester.turnKey());
		long cooldown = config.cooldownSeconds() * 1000L;

		if (last != null && now - last < cooldown) {
			long left = (cooldown - (now - last) + 999) / 1000;
			return RequestResult.of(RequestResult.Outcome.COOLDOWN, key, Long.toString(left));
		}

		MusicSession session = sessions.get(key);

		if (session != null && session.queue().countFor(requester) >= config.maxPendingPerPlayer()) {
			return RequestResult.of(RequestResult.Outcome.PENDING_LIMIT, key, Integer.toString(config.maxPendingPerPlayer()));
		}

		if (session != null && session.queue().size() >= config.maxQueueLength()) {
			return RequestResult.of(RequestResult.Outcome.QUEUE_FULL, key, Integer.toString(config.maxQueueLength()));
		}

		// counted from the ask, not the answer: spamming during a slow lookup is still spam
		lastRequestAt.put(requester.turnKey(), now);
		return null;
	}

	private Track resolve(String input) {
		try {
			return resolver.resolve(input);
		} catch (SourceException exception) {
			throw new CompletionException(exception);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new CompletionException(exception);
		}
	}

	private RequestResult failure(SessionKey key, Throwable error) {
		Throwable cause = unwrap(error);

		if (cause instanceof SourceException source) {
			RequestResult.Outcome outcome = switch (source.kind()) {
				case NOT_FOUND -> RequestResult.Outcome.NOT_FOUND;
				case PLAYLIST -> RequestResult.Outcome.PLAYLIST;
				case FAILED -> RequestResult.Outcome.FAILED;
			};
			return RequestResult.of(outcome, key, source.getMessage());
		}

		logger.error("Lỗi khi tìm bài hát.", cause);
		return RequestResult.of(RequestResult.Outcome.FAILED, key, String.valueOf(cause.getMessage()));
	}

	private RequestResult enqueue(Requester requester, SessionKey key, Track track, boolean next) {
		MusicConfig current = config;

		if (track.live() && !current.allowLive() && !requester.admin()) {
			return RequestResult.of(RequestResult.Outcome.LIVE_DISABLED, key, "");
		}

		boolean tooLong = !track.live()
			&& current.maxDurationSeconds() > 0
			&& track.durationSeconds() > current.maxDurationSeconds();

		if (tooLong && !requester.admin()) {
			return RequestResult.of(RequestResult.Outcome.TOO_LONG, key, Long.toString(current.maxDurationSeconds()));
		}

		MusicSession session = sessionFor(key);

		if (!requester.admin() && session.queue().countFor(requester) >= current.maxPendingPerPlayer()) {
			return RequestResult.of(RequestResult.Outcome.PENDING_LIMIT, key, Integer.toString(current.maxPendingPerPlayer()));
		}

		// a person asking takes over from autoplay: its waiting pick goes, and a
		// stopped session may pick again once this has played
		boolean hadPick = clearAutoplayPicks(session);
		session.autoplayHalted(false);

		if (isPlayingOrQueued(session, track.key())) {
			if (hadPick) {
				maybeAutoplay(session);
			}

			return RequestResult.of(RequestResult.Outcome.DUPLICATE, key, "");
		}

		TrackRequest request = TrackRequest.of(track, requester);

		if (next) {
			session.queue().addNext(request);
		} else {
			session.queue().add(request);
		}

		history.record("queued", key, request, "");
		// asked now so the answer is on disk long before the track starts
		lyrics.find(track);

		if (!session.active()) {
			advance(session);
			events.queued(key, request, 0);
			return RequestResult.queued(key, request, 0);
		}

		int position = session.queue().positionOf(request.id());
		prepareStandby(session);

		events.queued(key, request, position);
		return RequestResult.queued(key, request, position);
	}

	private static boolean isPlayingOrQueued(MusicSession session, String trackKey) {
		Playback playback = session.playback();

		if (playback != null && playback.request().track().key().equals(trackKey)) {
			return true;
		}

		TrackRequest loading = session.loading();

		if (loading != null && loading.track().key().equals(trackKey)) {
			return true;
		}

		return session.queue().containsTrack(trackKey);
	}

	// ----- controls -----

	public CompletableFuture<SkipResult> skip(Requester requester) {
		return skip(requester, contextFor(requester));
	}

	public CompletableFuture<SkipResult> skip(Requester requester, SessionKey key) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessions.get(key);
			TrackRequest current = currentOf(session);

			if (current == null) {
				return SkipResult.of(SkipResult.Outcome.NOTHING_PLAYING, null);
			}

			boolean unclaimed = current.requester().isAutoplay()
				&& requester.id() != null
				&& session.listeners().contains(requester.id());

			if (requester.admin() || current.requestedBy(requester) || unclaimed) {
				skipNow(session, current, requester, false);
				return SkipResult.of(SkipResult.Outcome.SKIPPED, current);
			}

			Playback playback = session.playback();

			if (playback == null) {
				// still loading; only its requester or an admin may cancel that
				return SkipResult.of(SkipResult.Outcome.NOTHING_PLAYING, current);
			}

			if (!session.listeners().contains(requester.id())) {
				return SkipResult.of(SkipResult.Outcome.NOT_LISTENING, current);
			}

			SkipVote vote = session.vote();

			if (vote == null || vote.playbackToken() != playback.token()) {
				vote = new SkipVote(playback.token());
				session.vote(vote);
			}

			SkipVote.Result result = vote.vote(requester.id(), session.listeners(), config.skipRatio(), System.currentTimeMillis());

			switch (result.outcome()) {
				case PASSED -> {
					skipNow(session, current, requester, true);
					return new SkipResult(SkipResult.Outcome.SKIPPED, current, result.votes(), result.required());
				}
				case ALREADY -> {
					return new SkipResult(SkipResult.Outcome.ALREADY_VOTED, current, result.votes(), result.required());
				}
				default -> {
					events.voteCounted(key, current, requester, result.votes(), result.required());
					return new SkipResult(SkipResult.Outcome.VOTED, current, result.votes(), result.required());
				}
			}
		}, control);
	}

	private void skipNow(MusicSession session, TrackRequest current, Requester by, boolean byVote) {
		history.record(byVote ? "skipped-vote" : "skipped", session.key(), current, by.name());
		events.trackSkipped(session.key(), current, by, byVote);
		advance(session);
	}

	/**
	 * Remove a waiting request by its place in the queue.
	 *
	 * @param position 1-based, as {@code /music queue} shows it
	 */
	public CompletableFuture<RemoveResult> remove(Requester requester, SessionKey key, int position) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessions.get(key);

			if (session == null) {
				return new RemoveResult(RemoveResult.Outcome.NOT_FOUND, null);
			}

			List<TrackRequest> ordered = session.queue().ordered();

			if (position < 1 || position > ordered.size()) {
				return new RemoveResult(RemoveResult.Outcome.NOT_FOUND, null);
			}

			TrackRequest target = ordered.get(position - 1);

			if (!requester.admin() && !target.requestedBy(requester)) {
				return new RemoveResult(RemoveResult.Outcome.NOT_YOURS, target);
			}

			session.queue().remove(target.id());
			prepareStandby(session);
			history.record("removed", key, target, requester.name());
			events.trackRemoved(key, target, requester);
			return new RemoveResult(RemoveResult.Outcome.REMOVED, target);
		}, control);
	}

	/** @return whether something was playing to pause or resume */
	public CompletableFuture<Boolean> pause(SessionKey key, boolean paused) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessions.get(key);

			if (session == null || session.playback() == null) {
				return false;
			}

			session.paused(paused);
			SessionChannel channel = session.channel();

			if (paused && channel != null) {
				channel.flush();
			}

			return true;
		}, control);
	}

	/** Clear the queue and stop what plays. @return whether anything was playing or waiting */
	public CompletableFuture<Boolean> stop(Requester by, SessionKey key) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessions.get(key);

			if (session == null || (!session.active() && session.queue().size() == 0)) {
				return false;
			}

			session.queue().clear();
			session.autoplayHalted(true);
			session.autoplayToken(0);
			history.record("stopped", key, currentOf(session), by.name());
			events.sessionStopped(key, by);
			advance(session);
			return true;
		}, control);
	}

	public CompletableFuture<Boolean> volume(SessionKey key, int percent) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessionFor(key);
			session.volume(Math.max(0, Math.min(200, percent)));
			return true;
		}, control);
	}

	// ----- playback -----

	/** Stop what plays (if anything) and start the next request, or go idle. Control thread only. */
	private void advance(MusicSession session) {
		Playback old = session.playback();
		session.vote(null);
		session.paused(false);

		if (old != null) {
			session.playback(null);
			old.decoder().close();
		}

		TrackRequest next = session.queue().poll();

		if (next == null) {
			discardStandby(session);
			session.loading(null, 0);
			SessionChannel channel = session.channel();

			if (channel != null) {
				channel.flush();
			}

			session.markIdle(System.currentTimeMillis());
			boolean picking = maybeAutoplay(session);

			// a pick from the radio already in hand has started loading through advance()
			if (session.active()) {
				return;
			}

			refresh();

			if (!picking) {
				events.sessionIdle(session.key());
			}

			return;
		}

		PcmDecoder ready = session.standbyDecoder();
		boolean standbyIsNext = session.standbyRequest() != null && session.standbyRequest().id().equals(next.id());

		if (standbyIsNext && ready != null) {
			// the gapless path: the decoder has been open and primed for a while
			long token = session.standbyToken();
			session.standby(null, 0, null);
			session.loading(next, token);
			begin(session, next, token, ready);
			refresh();
			return;
		}

		// not ready (or the queue changed under it): its download is shared with
		// the load below through the cache, so only the half-open decoder is lost
		discardStandby(session);

		long token = tokens.incrementAndGet();
		session.loading(next, token);
		refresh();
		load(session, next, token);
	}

	private void load(MusicSession session, TrackRequest request, long token) {
		Track track = request.track();
		MusicConfig current = config;
		CompletableFuture<PcmDecoder> opened;

		if (track.live()) {
			opened = CompletableFuture.supplyAsync(() -> openStream(current, track), work);
		} else {
			opened = cache.fetch(track).thenApplyAsync(path -> openFile(current, path), work);
		}

		opened
			.thenApplyAsync(MusicEngine::prime, work)
			.whenCompleteAsync((decoder, error) -> loaded(session, request, token, decoder, error), control);
	}

	private PcmDecoder openStream(MusicConfig current, Track track) {
		try {
			return PcmDecoder.stream(current, ytDlp.streamCommand(track));
		} catch (IOException exception) {
			throw new CompletionException(new SourceException(SourceException.Kind.FAILED, "không chạy được ffmpeg (" + exception.getMessage() + ")"));
		}
	}

	private static PcmDecoder openFile(MusicConfig current, Path path) {
		try {
			return PcmDecoder.file(current, path.toString());
		} catch (IOException exception) {
			throw new CompletionException(new SourceException(SourceException.Kind.FAILED, "không chạy được ffmpeg (" + exception.getMessage() + ")"));
		}
	}

	/** Wait for the first frames so playback does not open on an underrun. */
	private static PcmDecoder prime(PcmDecoder decoder) {
		long deadline = System.currentTimeMillis() + PRIME_TIMEOUT_MILLIS;

		try {
			while (!decoder.primed() && System.currentTimeMillis() < deadline) {
				Thread.sleep(50);
			}
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			decoder.close();
			throw new CompletionException(exception);
		}

		return decoder;
	}

	private void loaded(MusicSession session, TrackRequest request, long token, PcmDecoder decoder, Throwable error) {
		boolean stale = session.loadingToken() != token || session.loading() == null;

		if (stale) {
			// skipped or stopped while it loaded
			if (decoder != null) {
				decoder.close();
			}

			return;
		}

		String reason = null;

		if (error != null) {
			Throwable cause = unwrap(error);
			reason = cause instanceof SourceException ? cause.getMessage() : String.valueOf(cause);
		} else if (decoder == null) {
			reason = "không đọc được âm thanh";
		} else if (!decoder.primed() || (decoder.finished() && !decoder.producedAudio())) {
			reason = decoder.reason();
		}

		if (reason != null) {
			if (decoder != null) {
				decoder.close();
			}

			session.loading(null, 0);
			history.record("failed", session.key(), request, reason);
			events.trackFailed(session.key(), request, reason);
			advance(session);
			return;
		}

		begin(session, request, token, decoder);
	}

	/** Make a primed decoder the session's playback. Control thread only. */
	private void begin(MusicSession session, TrackRequest request, long token, PcmDecoder decoder) {
		Playback playback = new Playback(token, request, decoder);
		session.playback(playback);
		session.loading(null, 0);
		session.vote(new SkipVote(token));
		history.record("started", session.key(), request, "");
		session.played(request.track(), RECENT_TRACKS);

		if (!request.requester().isAutoplay()) {
			session.lastAsked(request.track());
		}

		recordHeard(session, request);

		events.trackStarted(session.snapshot(config.skipRatio()), request);
		lyrics.find(request.track()).thenAcceptAsync(found -> {
			playback.lyrics(found.orElse(null));

			// usually known before the track starts, since the lookup begins when
			// it is queued; said only while it is still the one playing
			if (found.isPresent() && session.playback() == playback) {
				events.lyricsFound(session.key(), request, found.get());
			}
		}, control);
		prepareStandby(session);
		// picked while this one plays, so the gapless standby can open it too
		maybeAutoplay(session);
	}

	/** Called by the pump when a playback runs out. */
	private void onPlaybackEnded(MusicSession session, Playback playback) {
		control.execute(() -> {
			if (session.playback() != playback) {
				return;
			}

			history.record("finished", session.key(), playback.request(), "");
			advance(session);
		});
	}

	/**
	 * Get whatever plays next ready to start on the frame the current track ends:
	 * downloaded, its decoder open and primed. A primed decoder sits blocked on
	 * its own small buffer, so waiting costs nothing. Called after anything that
	 * can change the head of the queue. Control thread only.
	 */
	private void prepareStandby(MusicSession session) {
		TrackRequest next = session.queue().peek();
		TrackRequest current = session.standbyRequest();

		if (next != null && current != null && current.id().equals(next.id())) {
			return;
		}

		discardStandby(session);

		// only behind something that is playing: an idle session starts its head at once anyway,
		// and a live stream opened early would start from stale audio
		if (next == null || next.track().live() || session.playback() == null) {
			return;
		}

		long token = tokens.incrementAndGet();
		MusicConfig settings = config;
		session.standby(next, token, null);

		cache.fetch(next.track())
			.thenApplyAsync(path -> openFile(settings, path), work)
			.thenApplyAsync(MusicEngine::prime, work)
			.whenCompleteAsync((decoder, error) -> {
				boolean stale = session.standbyToken() != token;
				boolean usable = error == null && decoder != null && decoder.primed()
					&& !(decoder.finished() && !decoder.producedAudio());

				if (stale || !usable) {
					if (decoder != null) {
						decoder.close();
					}

					if (!stale) {
						// leave it to the normal load, which reports the failure properly
						session.standby(null, 0, null);
					}

					return;
				}

				session.standby(next, token, decoder);
			}, control);
	}

	private static void discardStandby(MusicSession session) {
		PcmDecoder decoder = session.standbyDecoder();
		session.standby(null, 0, null);

		if (decoder != null) {
			decoder.close();
		}
	}

	private static TrackRequest currentOf(MusicSession session) {
		if (session == null) {
			return null;
		}

		Playback playback = session.playback();
		return playback != null ? playback.request() : session.loading();
	}

	// ----- autoplay -----

	/** Whether a session picks something itself when its queue runs dry. */
	public boolean autoplay(SessionKey key) {
		MusicSession session = sessions.get(key);
		return session != null ? session.autoplay() : config.autoplayByDefault();
	}

	/** @return whether it changed */
	public CompletableFuture<Boolean> setAutoplay(SessionKey key, boolean enabled) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessionFor(key);
			boolean changed = session.autoplay() != enabled;
			session.autoplay(enabled);

			if (enabled) {
				session.autoplayHalted(false);
				maybeAutoplay(session);
			} else {
				session.autoplayToken(0);

				if (clearAutoplayPicks(session)) {
					prepareStandby(session);
				}
			}

			return changed;
		}, control);
	}

	/**
	 * Start finding the next track when the queue is empty and autoplay may run.
	 * Control thread only.
	 *
	 * @return whether a pick is queued or on its way
	 */
	private boolean maybeAutoplay(MusicSession session) {
		MusicConfig current = config;

		if (!current.autoplayEnabled() || !session.autoplay() || session.autoplayHalted()) {
			return false;
		}

		if (session.queue().size() > 0) {
			return false;
		}

		if (session.autoplayToken() != 0) {
			return true;
		}

		// nobody would hear it: an empty server does not stream YouTube's radio to itself
		if (!hasAudience(session)) {
			return false;
		}

		Track asked = session.lastAsked();
		Track seed;

		if (asked != null && !asked.key().equals(session.radioSeed())) {
			// somebody asked for something since the last radio: follow them
			seed = asked;
		} else if (pickFromRadio(session)) {
			return true;
		} else {
			// that radio is played out: carry on from wherever it led
			session.lastAsked(null);
			seed = session.lastStarted();

			if (seed == null || seed.key().equals(session.radioSeed())) {
				return false;
			}
		}

		Track from = seed;
		Recommender source = recommender;
		long token = tokens.incrementAndGet();
		session.autoplayToken(token);

		CompletableFuture
			.supplyAsync(() -> related(source, from, current.autoplayCandidates()), work)
			.whenCompleteAsync((found, error) -> {
				if (session.autoplayToken() != token) {
					return;
				}

				session.autoplayToken(0);

				if (sessions.get(session.key()) != session) {
					return;
				}

				session.radioSeed(from.key());
				session.radio().clear();

				if (found != null) {
					session.radio().addAll(found);
				}

				boolean picked = session.queue().size() == 0
					&& session.autoplay()
					&& !session.autoplayHalted()
					&& pickFromRadio(session);

				if (!picked && !session.active() && session.queue().size() == 0) {
					events.sessionIdle(session.key());
				}
			}, control);

		return true;
	}

	private List<Track> related(Recommender source, Track seed, int limit) {
		try {
			return source.related(seed, limit);
		} catch (SourceException exception) {
			logger.warn("Không lấy được bài gợi ý cho " + seed.title() + ": " + exception.getMessage());
			return List.of();
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			return List.of();
		}
	}

	/** Queue the best unplayed recommendation in hand. Control thread only. */
	private boolean pickFromRadio(MusicSession session) {
		MusicConfig current = config;
		Track candidate;

		while ((candidate = session.radio().pollFirst()) != null) {
			boolean tooLong = current.maxDurationSeconds() > 0 && candidate.durationSeconds() > current.maxDurationSeconds();

			if (candidate.live() || !candidate.hasDuration() || tooLong) {
				continue;
			}

			if (session.playedRecently(candidate.key()) || isPlayingOrQueued(session, candidate.key())) {
				continue;
			}

			TrackRequest request = TrackRequest.of(candidate, Requester.autoplay(current.autoplayName()));
			session.queue().add(request);
			history.record("autoplay", session.key(), request, "");
			lyrics.find(candidate);

			if (session.active()) {
				prepareStandby(session);
			} else {
				advance(session);
			}

			return true;
		}

		return false;
	}

	/** Take autoplay's waiting picks out of the queue. @return whether there were any */
	private static boolean clearAutoplayPicks(MusicSession session) {
		boolean removed = false;
		session.autoplayToken(0);

		for (TrackRequest request : session.queue().ordered()) {
			if (request.requester().isAutoplay()) {
				session.queue().remove(request.id());
				removed = true;
			}
		}

		return removed;
	}

	/** Whether anyone would hear this session if it played: the same rule {@link #refresh()} applies. */
	private boolean hasAudience(MusicSession session) {
		VoicechatServerApi api = voice;

		if (api == null) {
			return false;
		}

		for (UUID player : online.keySet()) {
			if (!prefs.listening(player)) {
				continue;
			}

			VoicechatConnection connection = api.getConnectionOf(player);

			if (connection == null || !connection.isConnected() || connection.isDisabled()) {
				continue;
			}

			Group group = connection.getGroup();

			if (!session.key().isServer()) {
				if (group != null && group.getId().equals(session.key().group())) {
					return true;
				}

				continue;
			}

			if (group == null) {
				return true;
			}

			MusicSession own = sessions.get(SessionKey.group(group.getId()));

			if (own == null || !own.active()) {
				return true;
			}
		}

		return false;
	}

	// ----- favorites and history -----

	/**
	 * Put a starting track in the history of everyone hearing it, and of the
	 * person who asked for it even when they do not. Written off the control
	 * thread: it is a file per player.
	 */
	private void recordHeard(MusicSession session, TrackRequest request) {
		Set<UUID> players = new java.util.HashSet<>(session.listeners());
		UUID asker = request.requester().id();

		if (asker != null && !request.requester().isAutoplay() && online.containsKey(asker)) {
			players.add(asker);
		}

		if (players.isEmpty()) {
			return;
		}

		Track track = request.track();
		work.execute(() -> {
			for (UUID player : players) {
				heard.push(player, track);
			}
		});
	}

	/** What a player has heard, newest first, each track once. */
	public List<PlayerTracks.Entry> history(UUID player) {
		return heard.list(player);
	}

	/** An entry of a player's favorites ({@code favorites}) or history, by position or id. */
	public PlayerTracks.Entry findEntry(UUID player, boolean favoritesList, String target) {
		return (favoritesList ? favorites : heard).find(player, target);
	}

	/** Like a track that is not playing, such as one from a player's history. */
	public LikeResult like(UUID player, Track track) {
		LikeResult.Outcome outcome = switch (favorites.add(player, track)) {
			case ADDED -> LikeResult.Outcome.LIKED;
			case ALREADY -> LikeResult.Outcome.ALREADY_LIKED;
			case FULL -> LikeResult.Outcome.FULL;
		};
		return new LikeResult(outcome, track);
	}

	/** A player's liked tracks, newest first. */
	public List<PlayerTracks.Entry> favorites(UUID player) {
		return favorites.list(player);
	}

	public boolean liked(UUID player, String trackKey) {
		return favorites.contains(player, trackKey);
	}

	/** @return the removed entry, or null when it was not a favorite */
	public PlayerTracks.Entry unfavorite(UUID player, String trackKey) {
		return favorites.remove(player, trackKey);
	}

	public int favoritesLimit() {
		return favorites.limit();
	}

	/** What a player hears now (or would, in their own session): null when nothing plays. */
	public Track playingFor(UUID player) {
		TrackRequest current = currentOf(sessionOf(player));
		return current == null ? null : current.track();
	}

	/** The session a player hears, or their own context's when they hear none; null when neither plays. */
	private MusicSession sessionOf(UUID player) {
		for (MusicSession session : sessions.values()) {
			if (session.listeners().contains(player) && currentOf(session) != null) {
				return session;
			}
		}

		MusicSession own = sessions.get(contextOf(player));
		return currentOf(own) == null ? null : own;
	}

	/**
	 * Like or unlike what the player hears now. Liking keeps the track in their
	 * favorites.
	 */
	public CompletableFuture<LikeResult> like(UUID player, boolean like) {
		return CompletableFuture.supplyAsync(() -> {
			MusicSession session = sessionOf(player);
			TrackRequest current = currentOf(session);

			if (current == null) {
				return new LikeResult(LikeResult.Outcome.NOTHING_PLAYING, null);
			}

			Track track = current.track();

			if (!like) {
				return favorites.remove(player, track.key()) != null
					? new LikeResult(LikeResult.Outcome.UNLIKED, track)
					: new LikeResult(LikeResult.Outcome.NOT_LIKED, track);
			}

			LikeResult result = like(player, track);

			if (result.outcome() == LikeResult.Outcome.LIKED) {
				events.trackLiked(session.key(), current, player, online.getOrDefault(player, "?"));
			}

			return result;
		}, control);
	}

	// ----- sessions and listeners -----

	private MusicSession sessionFor(SessionKey key) {
		return sessions.computeIfAbsent(key, ignored -> {
			MusicSession session = new MusicSession(key, groupName(key), config.volumePercent(), config.autoplayByDefault());
			openChannel(session);
			return session;
		});
	}

	private String groupName(SessionKey key) {
		if (key.isServer()) {
			return null;
		}

		VoicechatServerApi api = voice;
		Group group = api == null ? null : api.getGroup(key.group());
		return group == null ? null : group.getName();
	}

	private void openChannel(MusicSession session) {
		VoicechatServerApi api = voice;

		if (api == null || session.channel() != null) {
			return;
		}

		try {
			session.channel(SessionChannel.open(api, logger, config.bitrate()));
		} catch (RuntimeException exception) {
			logger.error("Không mở được kênh âm thanh cho voice chat.", exception);
		}
	}

	private static void closeChannel(MusicSession session) {
		SessionChannel channel = session.channel();

		if (channel != null) {
			session.channel(null);
			channel.close();
		}
	}

	/** Forget a group's session entirely: its group is gone, or it sat idle too long. */
	private void drop(MusicSession session) {
		sessions.remove(session.key());
		session.queue().clear();
		discardStandby(session);
		session.loading(null, 0);
		Playback playback = session.playback();

		if (playback != null) {
			session.playback(null);
			playback.decoder().close();
		}

		closeChannel(session);
	}

	private void guarded() {
		try {
			refresh();
			housekeeping();
		} catch (RuntimeException exception) {
			logger.error("Lỗi khi cập nhật người nghe nhạc.", exception);
		}
	}

	/** Recompute every session's listeners and point each channel at them. Control thread only. */
	private void refresh() {
		VoicechatServerApi api = voice;
		Map<SessionKey, Map<UUID, VoicechatConnection>> targets = new HashMap<>();

		if (api != null) {
			for (UUID player : online.keySet()) {
				if (!prefs.listening(player)) {
					continue;
				}

				VoicechatConnection connection = api.getConnectionOf(player);

				if (connection == null || !connection.isConnected() || connection.isDisabled()) {
					continue;
				}

				MusicSession chosen = null;
				Group group = connection.getGroup();

				if (group != null) {
					MusicSession own = sessions.get(SessionKey.group(group.getId()));

					if (own != null) {
						own.label(group.getName());

						if (own.active()) {
							chosen = own;
						}
					}
				}

				if (chosen == null) {
					MusicSession radio = sessions.get(SessionKey.SERVER);

					if (radio != null && radio.active()) {
						chosen = radio;
					}
				}

				if (chosen != null) {
					targets.computeIfAbsent(chosen.key(), ignored -> new HashMap<>()).put(player, connection);
				}
			}
		}

		for (MusicSession session : sessions.values()) {
			Map<UUID, VoicechatConnection> wanted = targets.getOrDefault(session.key(), Map.of());
			session.listeners(wanted.keySet());
			openChannel(session);
			SessionChannel channel = session.channel();

			if (channel != null) {
				channel.retarget(wanted);
			}
		}
	}

	private void housekeeping() {
		refreshCount++;
		long now = System.currentTimeMillis();
		VoicechatServerApi api = voice;

		for (MusicSession session : List.copyOf(sessions.values())) {
			SkipVote vote = session.vote();

			if (vote != null && vote.expired(now, config.voteSeconds())) {
				session.vote(null);
			}

			if (session.key().isServer()) {
				continue;
			}

			boolean groupGone = api != null && api.getGroup(session.key().group()) == null;
			boolean idleTooLong = !session.active()
				&& session.queue().size() == 0
				&& now - session.idleSinceMillis() > config.groupIdleSeconds() * 1000L;

			if (groupGone || idleTooLong) {
				drop(session);
			}
		}

		if (refreshCount % 600 == 30) {
			cache.evict(Set.of());
			lyrics.evict();
		}
	}

	@Override
	public void close() {
		pump.close();

		try {
			control.submit(() -> {
				for (MusicSession session : List.copyOf(sessions.values())) {
					drop(session);
				}
			}).get(5, TimeUnit.SECONDS);
		} catch (Exception exception) {
			logger.warn("Không dọn được phiên nhạc kịp lúc tắt: " + exception.getMessage());
		}

		control.shutdownNow();
		work.shutdownNow();
	}

	private static Throwable unwrap(Throwable error) {
		Throwable cause = error;

		while (cause instanceof CompletionException && cause.getCause() != null) {
			cause = cause.getCause();
		}

		return cause;
	}

	private static ThreadFactory threads(String name) {
		AtomicInteger counter = new AtomicInteger();
		return runnable -> {
			Thread thread = new Thread(runnable, name + "-" + counter.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		};
	}

	/** Players this engine believes are online; the platform keeps it current. */
	public Collection<UUID> online() {
		return online.keySet();
	}
}
