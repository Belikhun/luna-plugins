package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.music.api.model.Track;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;
import dev.belikhun.luna.music.mc.compat.MusicCompat;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One boss bar per playing session, shown to exactly that session's listeners:
 * the title, who asked for it, how far it has got and any open skip vote. A
 * listener of a voice group's session sees that session's bar, never the radio's.
 *
 * A title too long for the bar scrolls inside a fixed window, while the icon,
 * the requester, the time and the vote stay where they are, so the bar never
 * changes width. The scroll restarts with every new track.
 */
final class MusicBossBars {
	/** Server ticks between updates: five a second, one scroll step each. */
	static final int UPDATE_TICKS = 4;

	/** Steps a lap holds still at the start of the title: two seconds. */
	private static final int SCROLL_PAUSE_STEPS = 10;

	/** Which track a bar is scrolling, and how far it has got. */
	private static final class Scroll {
		private UUID request;
		private int step;
	}

	private final MusicRuntime runtime;
	private final Map<SessionKey, ServerBossEvent> bars = new HashMap<>();
	private final Map<SessionKey, Scroll> scrolls = new HashMap<>();

	MusicBossBars(MusicRuntime runtime) {
		this.runtime = runtime;
	}

	void update(boolean enabled, int titleWidth) {
		Set<SessionKey> seen = new HashSet<>();

		if (enabled) {
			for (SessionSnapshot snapshot : runtime.engine().snapshots()) {
				if (!snapshot.active() || snapshot.current() == null) {
					continue;
				}

				seen.add(snapshot.key());
				ServerBossEvent bar = bars.computeIfAbsent(snapshot.key(), ignored -> MusicCompat.bossEvent(Component.empty()));
				bar.setName(name(snapshot, scrollStep(snapshot), titleWidth));
				bar.setProgress(progress(snapshot));
				MusicCompat.bossKiai(bar, snapshot.lyrics() != null && snapshot.lyrics().kiaiAt(LyricsStage.heard(snapshot, runtime.stageSettings())));
				retarget(bar, snapshot.listeners());
			}
		}

		scrolls.keySet().retainAll(seen);

		bars.entrySet().removeIf(entry -> {
			if (seen.contains(entry.getKey())) {
				return false;
			}

			entry.getValue().removeAllPlayers();
			return true;
		});
	}

	private void retarget(ServerBossEvent bar, Set<UUID> listeners) {
		for (ServerPlayer player : Set.copyOf(bar.getPlayers())) {
			if (!listeners.contains(player.getUUID())) {
				bar.removePlayer(player);
			}
		}

		for (UUID listener : listeners) {
			ServerPlayer player = runtime.server().getPlayerList().getPlayer(listener);

			if (player != null) {
				bar.addPlayer(player);
			}
		}
	}

	private int scrollStep(SessionSnapshot snapshot) {
		Scroll scroll = scrolls.computeIfAbsent(snapshot.key(), ignored -> new Scroll());
		UUID request = snapshot.current().id();

		if (!request.equals(scroll.request)) {
			scroll.request = request;
			scroll.step = 0;
		} else if (snapshot.state() != SessionSnapshot.State.PAUSED) {
			scroll.step++;
		}

		return scroll.step;
	}

	private Component name(SessionSnapshot snapshot, int step, int titleWidth) {
		MusicMessages messages = runtime.messages();
		TrackRequest current = snapshot.current();
		Track track = current.track();
		String full = track.uploader().isBlank() || track.title().contains(track.uploader())
			? track.title()
			: track.title() + " · " + track.uploader();
		String gap = messages.mini("bossbar.scroll-gap", null);
		String title = MusicFormat.marquee(full, titleWidth, step, SCROLL_PAUSE_STEPS, gap);
		String skip = snapshot.votes() > 0
			? messages.mini("bossbar.skip", MusicMessages.Args.of()
				.text("votes", snapshot.votes())
				.text("required", snapshot.votesRequired()))
			: "";

		MusicMessages.Args args = MusicMessages.Args.of()
			.text("title", title)
			.text("requester", current.requester().name())
			.mini("time", runtime.timeMini(snapshot.elapsedSeconds(), track))
			.mini("skip", skip);

		String key = switch (snapshot.state()) {
			case LOADING -> "bossbar.loading";
			case PAUSED -> "bossbar.paused";
			default -> track.live() ? "bossbar.live" : "bossbar.playing";
		};

		return messages.plain(key, args);
	}

	private static float progress(SessionSnapshot snapshot) {
		Track track = snapshot.current().track();

		if (snapshot.state() == SessionSnapshot.State.LOADING) {
			return 0f;
		}

		if (!track.hasDuration()) {
			return 1f;
		}

		return Math.max(0f, Math.min(1f, snapshot.elapsedSeconds() / (float) track.durationSeconds()));
	}

	void forget(ServerPlayer player) {
		for (ServerBossEvent bar : bars.values()) {
			bar.removePlayer(player);
		}
	}

	void close() {
		for (ServerBossEvent bar : bars.values()) {
			bar.removeAllPlayers();
		}

		bars.clear();
		scrolls.clear();
	}
}
