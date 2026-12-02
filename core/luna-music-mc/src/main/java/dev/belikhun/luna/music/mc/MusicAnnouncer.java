package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.music.api.MusicListener;
import dev.belikhun.luna.music.api.lyrics.Lyrics;
import dev.belikhun.luna.music.api.lyrics.LunaLyricsClient;
import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The engine's news, as chat lines to the people it concerns: whoever hears the
 * session, and the requester of the track in question.
 *
 * The person who caused an event already got an answer to their command, so
 * they are left out of its broadcast; a "you added X" and an "alice added X"
 * for the same click is one line too many.
 */
final class MusicAnnouncer implements MusicListener {
	private final MusicRuntime runtime;

	MusicAnnouncer(MusicRuntime runtime) {
		this.runtime = runtime;
	}

	private MusicMessages messages() {
		return runtime.messages();
	}

	@Override
	public void queued(SessionKey session, TrackRequest request, int position) {
		if (position == 0) {
			// it starts at once, and trackStarted is about to say so
			return;
		}

		var line = messages().chat("announce.queued", MusicMessages.Args.of()
			.text("requester", request.requester().name())
			.text("title", request.track().title())
			.text("position", position));
		runtime.announceTo(othersHearing(session, request.requester()), line);
	}

	@Override
	public void trackStarted(SessionSnapshot session, TrackRequest request) {
		var line = messages().chat("announce.now-playing", MusicMessages.Args.of()
			.text("title", request.track().title())
			.text("duration", MusicFormat.duration(request.track()))
			.text("requester", request.requester().name()));
		var withLike = net.minecraft.network.chat.Component.empty()
			.append(line)
			.append(messages().plain("announce.now-playing-like", null));
		runtime.announce(session.key(), request, withLike);
	}

	@Override
	public void trackFailed(SessionKey session, TrackRequest request, String reason) {
		var line = messages().chat("announce.failed", MusicMessages.Args.of()
			.text("title", request.track().title())
			.text("reason", reason));
		runtime.announce(session, request, line);
	}

	@Override
	public void trackSkipped(SessionKey session, TrackRequest request, Requester by, boolean byVote) {
		var line = byVote
			? messages().chat("announce.skipped-vote", MusicMessages.Args.of("title", request.track().title()))
			: messages().chat("announce.skipped", MusicMessages.Args.of()
				.text("by", by.name())
				.text("title", request.track().title()));
		runtime.announce(session, request, line);
	}

	@Override
	public void trackRemoved(SessionKey session, TrackRequest request, Requester by) {
		if (request.requestedBy(by)) {
			return;
		}

		// an admin took somebody's request out; that somebody should know
		if (request.requester().id() != null) {
			runtime.send(request.requester().id(), messages().chat("announce.removed", MusicMessages.Args.of()
				.text("by", by.name())
				.text("title", request.track().title())));
		}
	}

	@Override
	public void voteCounted(SessionKey session, TrackRequest request, Requester voter, int votes, int required) {
		var line = messages().chat("announce.vote", MusicMessages.Args.of()
			.text("voter", voter.name())
			.text("title", request.track().title())
			.text("votes", votes)
			.text("required", required));
		runtime.announceTo(othersHearing(session, voter), line);
	}

	@Override
	public void lyricsFound(SessionKey session, TrackRequest request, Lyrics lyrics) {
		if (!runtime.lyricsShown()) {
			return;
		}

		Set<UUID> watching = runtime.engine().snapshot(session)
			.map(SessionSnapshot::listeners)
			.orElse(Set.of())
			.stream()
			.filter(player -> runtime.engine().lyricsVisible(player))
			.collect(java.util.stream.Collectors.toSet());

		if (watching.isEmpty()) {
			return;
		}

		String timing = messages().mini(lyrics.lines().isEmpty()
			? "lyrics.timing.instrumental"
			: lyrics.wordTimed() ? "lyrics.timing.words" : "lyrics.timing.lines", null);

		if (lyrics.hasTiming()) {
			double bpm = lyrics.timing().get(0).bpm();
			String shown = bpm == Math.rint(bpm) ? String.valueOf((long) bpm) : String.valueOf(bpm);
			timing += messages().mini("lyrics.timing.beat", MusicMessages.Args.of("bpm", shown));
		}

		if (!lyrics.languages().isEmpty()) {
			timing += messages().mini("lyrics.timing.language", MusicMessages.Args.of("languages", languageNames(lyrics.languages())));
		}

		String key = lyrics.source().isBlank() ? "announce.lyrics-unknown" : "announce.lyrics";
		MusicMessages.Args args = MusicMessages.Args.of().mini("timing", timing);

		if (LunaLyricsClient.SOURCE.equals(lyrics.source())) {
			// the store's own wordmark, its credits on hover
			String brand = lyrics.credits().isBlank()
				? messages().mini("lyrics.brand", null)
				: messages().mini("lyrics.brand-credits", MusicMessages.Args.of().raw("credits", lyrics.credits()));
			args.mini("source", brand);
		} else {
			args.text("source", lyrics.source());
		}

		runtime.announceTo(watching, messages().chat(key, args));
	}

	/** Language tags as names in the server's language (Vietnamese), the tag itself when Java does not know it. */
	private static String languageNames(List<String> tags) {
		Locale shownIn = Locale.forLanguageTag("vi");
		List<String> names = new java.util.ArrayList<>();

		for (String tag : tags) {
			Locale locale = Locale.forLanguageTag(tag);
			String name = locale.getDisplayLanguage(shownIn);

			if (name.isBlank() || name.equalsIgnoreCase(locale.getLanguage())) {
				name = tag.toUpperCase(Locale.ROOT);
			} else {
				name = name.substring(0, 1).toUpperCase(shownIn) + name.substring(1);
			}

			names.add(name);
		}

		return String.join(", ", names);
	}

	@Override
	public void trackLiked(SessionKey session, TrackRequest request, UUID player, String name) {
		Set<UUID> listeners = runtime.engine().snapshot(session)
			.map(SessionSnapshot::listeners)
			.orElse(Set.of());
		Set<UUID> told = new java.util.HashSet<>(listeners);
		told.add(player);

		runtime.announceTo(told, messages().chat("announce.liked", MusicMessages.Args.of()
			.text("player", name)
			.text("title", request.track().title())));
		runtime.hearts(told);
	}

	@Override
	public void sessionStopped(SessionKey session, Requester by) {
		var line = messages().chat("announce.stopped", MusicMessages.Args.of("by", by.name()));
		runtime.announceTo(othersHearing(session, by), line);
	}

	@Override
	public void sessionIdle(SessionKey session) {
		// listeners are recomputed before this fires, and an idle session has none;
		// so the people told are the ones in its context
		var line = messages().chat("announce.idle", null);
		runtime.announceTo(runtime.engine().online().stream()
			.filter(player -> runtime.engine().contextOf(player).equals(session))
			.filter(player -> runtime.engine().listening(player))
			.toList(), line);
	}

	private Set<UUID> othersHearing(SessionKey session, Requester except) {
		Set<UUID> listeners = runtime.engine().snapshot(session)
			.map(SessionSnapshot::listeners)
			.orElse(Set.of());

		if (except == null || except.id() == null) {
			return listeners;
		}

		return listeners.stream()
			.filter(player -> !player.equals(except.id()))
			.collect(java.util.stream.Collectors.toSet());
	}
}
