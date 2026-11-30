package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.api.string.MiniText;
import dev.belikhun.luna.music.api.lyrics.Lyrics;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;
import dev.belikhun.luna.music.mc.compat.LyricDisplay;
import dev.belikhun.luna.music.mc.compat.MusicCompat;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Lyrics and particles in the world around each listener, as packets only they receive.
 *
 * A line appears as its first word is sung, off to one side of where the
 * player is looking, never on the crosshair. It drifts down and tilts slowly,
 * its words lighting up one by one, then fades. Everything a line does is one
 * function of its age ({@link #frame}); the server sends a target a few ticks
 * ahead every few ticks and the client interpolates between them, which is
 * what makes the motion smooth at a handful of packets a second. A word
 * lighting up is the same kind of update with new text.
 *
 * Lines stay where they appeared and keep the facing they appeared with: the
 * text is hung in the world, not on the screen, so turning your head moves it
 * across your view and walking past shows it from the side. A player on the move
 * gets lines placed ahead of them and larger, or they would be left behind.
 *
 * Particles follow the engine's beat counter: a small burst to either side on
 * each kick, and a few drifting petals while the music is loud.
 */
final class LyricsStage {
	/**
	 * How it looks, from config.yml.
	 *
	 * @param leadMillis lines appear this much ahead of the audio: a voice packet
	 *                   reaches a player's ears a little after it leaves the server
	 */
	record Settings(boolean lyrics, boolean particles, long leadMillis, float distance, float scale, int lineWidth, boolean glow) {
	}

	/** Ticks between two targets sent for one line. */
	private static final int KEY_TICKS = 3;

	private static final int FADE_IN_TICKS = 8;
	private static final int FADE_OUT_TICKS = 14;

	/** A line lingers this long after its last word. */
	private static final int LINGER_TICKS = 22;

	private static final int MIN_LIFE_TICKS = 40;
	private static final int MAX_LIFE_TICKS = 220;

	/** More lines than this at once and the oldest is hurried out. */
	private static final int MAX_LINES = 4;

	/** Where successive lines go: side (-1 left, 1 right) and degrees above the look direction. */
	private static final float[][] SLOTS = {
		{-1f, 13f},
		{1f, 15f},
		{-1f, -7f},
		{1f, -5f},
	};

	/** Which line of which track a session is up to. */
	private static final class Cursor {
		private UUID request;
		private int nextLine;
		private int beats;
		private long lastBurstTick;
	}

	/** One line in the air for one player. */
	private static final class Floating {
		private final LyricDisplay display;

		/** A faint tinted copy just behind and below the text: the nearest a text display gets to a glow. */
		private final LyricDisplay halo;
		private final SessionKey session;
		private final UUID request;
		private final Lyrics.Line line;
		private final float side;
		private final float scale;
		private int life;
		private int age;
		private int nextKeyAge;
		private int shownWord = Integer.MIN_VALUE;

		private Floating(LyricDisplay display, LyricDisplay halo, SessionKey session, UUID request, Lyrics.Line line, float side, float scale, int life) {
			this.display = display;
			this.halo = halo;
			this.session = session;
			this.request = request;
			this.line = line;
			this.side = side;
			this.scale = scale;
			this.life = life;
		}
	}

	private final MusicRuntime runtime;
	private final Random random = new Random();
	private final Map<SessionKey, Cursor> cursors = new HashMap<>();
	private final Map<UUID, List<Floating>> floating = new HashMap<>();
	private final Map<UUID, Vec3> lastPositions = new HashMap<>();
	private final Map<UUID, Vec3> velocities = new HashMap<>();
	private final Map<UUID, Integer> slots = new HashMap<>();

	/** Ticks of hearts each player still has coming, after somebody liked the song. */
	private final Map<UUID, Integer> hearts = new HashMap<>();
	private long tick;

	LyricsStage(MusicRuntime runtime) {
		this.runtime = runtime;
	}

	/** Once per server tick, on the server thread. */
	void tick(Settings settings) {
		tick++;
		trackMovement();

		Map<SessionKey, SessionSnapshot> snapshots = new HashMap<>();

		for (SessionSnapshot snapshot : runtime.engine().snapshots()) {
			snapshots.put(snapshot.key(), snapshot);
		}

		for (SessionSnapshot snapshot : snapshots.values()) {
			advance(snapshot, settings);
		}

		cursors.keySet().retainAll(snapshots.keySet());
		animate(snapshots, settings);
		floatHearts();
	}

	/** How long a like's hearts keep rising around a player. */
	private static final int HEART_TICKS = 50;

	/**
	 * Somebody liked the song: hearts rise around everyone hearing it who has
	 * the lyrics and effects on. Server thread only.
	 */
	void hearts(Iterable<UUID> listeners) {
		for (UUID listener : listeners) {
			if (runtime.engine().lyricsVisible(listener)) {
				hearts.put(listener, HEART_TICKS);
			}
		}
	}

	private void floatHearts() {
		if (hearts.isEmpty()) {
			return;
		}

		var each = hearts.entrySet().iterator();

		while (each.hasNext()) {
			Map.Entry<UUID, Integer> entry = each.next();
			ServerPlayer player = runtime.server().getPlayerList().getPlayer(entry.getKey());
			int left = entry.getValue() - 1;

			if (player == null || left <= 0) {
				each.remove();
				continue;
			}

			entry.setValue(left);

			// a few at a time over a couple of seconds reads as a flutter; all at once is a puff
			if (left % 3 != 0) {
				continue;
			}

			for (int count = 0; count < 2; count++) {
				double angle = random.nextDouble() * Math.PI * 2;
				double radius = 1.2 + random.nextDouble() * 1.8;
				double x = player.getX() + Math.cos(angle) * radius;
				double y = player.getY() + 0.4 + random.nextDouble() * 2.0;
				double z = player.getZ() + Math.sin(angle) * radius;
				MusicCompat.particles(player, ParticleTypes.HEART, x, y, z, 0.1f, 0.1f, 0.1f, 0f, 1);
			}
		}
	}

	private void trackMovement() {
		for (ServerPlayer player : runtime.server().getPlayerList().getPlayers()) {
			Vec3 now = player.position();
			Vec3 before = lastPositions.put(player.getUUID(), now);

			if (before != null) {
				Vec3 step = now.subtract(before);

				// a teleport is not a speed
				velocities.put(player.getUUID(), step.lengthSqr() > 100 ? Vec3.ZERO : step);
			}
		}
	}

	/** Start the lines whose time has come, and answer the beat. */
	private void advance(SessionSnapshot snapshot, Settings settings) {
		Cursor cursor = cursors.computeIfAbsent(snapshot.key(), ignored -> new Cursor());
		boolean playing = snapshot.state() == SessionSnapshot.State.PLAYING && snapshot.current() != null;

		if (!playing) {
			cursor.beats = snapshot.beats();
			return;
		}

		UUID request = snapshot.current().id();
		Lyrics lyrics = snapshot.lyrics();
		long now = snapshot.lyricsMillis() + settings.leadMillis();

		if (!request.equals(cursor.request)) {
			cursor.request = request;
			cursor.nextLine = -1;
		}

		if (settings.lyrics() && lyrics != null) {
			if (cursor.nextLine < 0) {
				// joined mid-song, or the lyrics only just arrived: start from here, not from the top
				cursor.nextLine = lyrics.firstLineFrom(now - 400);
			}

			while (cursor.nextLine < lyrics.lines().size() && lyrics.lines().get(cursor.nextLine).startMillis() <= now) {
				Lyrics.Line line = lyrics.lines().get(cursor.nextLine);
				cursor.nextLine++;

				// a line already over (an offset jumped the clock forward) is not worth showing
				if (line.endMillis() < now - 500) {
					continue;
				}

				for (UUID listener : snapshot.listeners()) {
					spawn(listener, snapshot.key(), request, line, settings);
				}
			}
		}

		if (settings.particles()) {
			particles(snapshot, cursor);
		}

		cursor.beats = snapshot.beats();
	}

	private void spawn(UUID listener, SessionKey session, UUID request, Lyrics.Line line, Settings settings) {
		if (!runtime.engine().lyricsVisible(listener)) {
			return;
		}

		ServerPlayer player = runtime.server().getPlayerList().getPlayer(listener);

		if (player == null) {
			return;
		}

		List<Floating> lines = floating.computeIfAbsent(listener, ignored -> new ArrayList<>());

		if (lines.size() >= MAX_LINES) {
			Floating oldest = lines.get(0);
			oldest.life = Math.min(oldest.life, oldest.age + FADE_OUT_TICKS);
		}

		int slotIndex = slots.merge(listener, 1, Integer::sum) % SLOTS.length;
		float side = SLOTS[slotIndex][0];
		float yawOffset = side * (27f + random.nextFloat() * 11f);
		float pitchOffset = SLOTS[slotIndex][1] + (random.nextFloat() * 4f - 2f);

		Vec3 velocity = velocities.getOrDefault(listener, Vec3.ZERO);
		double speed = Math.sqrt(velocity.x * velocity.x + velocity.z * velocity.z);

		// someone running or flying gets the line further out and bigger, and led by
		// where they will be when it is half sung
		float distance = settings.distance() + (float) Math.min(10, speed * 9);
		float scale = settings.scale() * (1f + (float) Math.min(1.2, speed * 1.4));
		int life = Math.max(MIN_LIFE_TICKS, Math.min(MAX_LIFE_TICKS, (int) ((line.endMillis() - line.startMillis()) / 50) + LINGER_TICKS + FADE_IN_TICKS));
		Vec3 lead = velocity.scale(Math.min(30, life * 0.4));

		float yaw = player.getYRot() + yawOffset;
		float elevation = Math.max(-28f, Math.min(52f, -player.getXRot() + pitchOffset));
		Vec3 direction = direction(yaw, elevation);
		Vec3 anchor = player.getEyePosition().add(direction.scale(distance)).add(lead);

		Floating draft = new Floating(null, null, session, request, line, side, scale, life);
		LyricDisplay halo = null;

		// fixed in the world, turned towards where its reader stands as it appears
		// (or will stand, for someone on the move); it does not follow the camera after that
		Vec3 reader = player.getEyePosition().add(lead).subtract(anchor);
		double flat = Math.sqrt(reader.x * reader.x + reader.z * reader.z);
		float facingYaw = (float) Math.toDegrees(Math.atan2(-reader.x, reader.z));
		float facingPitch = (float) -Math.toDegrees(Math.atan2(reader.y, flat));

		if (settings.glow()) {
			// spawned first so the text proper is drawn after it
			halo = LyricDisplay.spawn(player, anchor.x, anchor.y, anchor.z, facingYaw, facingPitch, settings.lineWidth(), halo(frame(draft, 0, haloText(line))));
		}

		LyricDisplay display = LyricDisplay.spawn(player, anchor.x, anchor.y, anchor.z, facingYaw, facingPitch, settings.lineWidth(), frame(draft, 0, text(line, -1)));
		lines.add(new Floating(display, halo, session, request, line, side, scale, life));

		if (settings.particles()) {
			// a few sparks where the line appears
			MusicCompat.particles(player, ParticleTypes.WAX_OFF, anchor.x, anchor.y + 0.6, anchor.z, 1.1f * scale, 0.3f, 1.1f * scale, 0.5f, 5);
		}
	}

	/** Age every line, light its words, send its next target, and take down the finished ones. */
	private void animate(Map<SessionKey, SessionSnapshot> snapshots, Settings settings) {
		Iterator<Map.Entry<UUID, List<Floating>>> players = floating.entrySet().iterator();

		while (players.hasNext()) {
			Map.Entry<UUID, List<Floating>> entry = players.next();
			ServerPlayer player = runtime.server().getPlayerList().getPlayer(entry.getKey());
			Iterator<Floating> lines = entry.getValue().iterator();

			while (lines.hasNext()) {
				Floating line = lines.next();

				// a player who left, respawned or changed dimension has a new connection or a new
				// world: their client dropped the entity already
				if (player == null || player != line.display.viewer() || player.isRemoved()) {
					lines.remove();
					continue;
				}

				line.age++;

				if (line.age >= line.life) {
					remove(line);
					lines.remove();
					continue;
				}

				SessionSnapshot snapshot = snapshots.get(line.session);
				boolean current = snapshot != null && snapshot.current() != null && snapshot.current().id().equals(line.request);

				if (!current) {
					// skipped or stopped: bow out instead of singing on
					line.life = Math.min(line.life, line.age + FADE_OUT_TICKS);
				}

				int word = current
					? wordAt(line.line, snapshot.lyricsMillis() + settings.leadMillis())
					: line.line.words().size();

				if (line.age < line.nextKeyAge && word == line.shownWord) {
					continue;
				}

				int ahead = Math.min(KEY_TICKS, line.life - line.age);
				line.shownWord = word;
				line.nextKeyAge = line.age + ahead;
				line.display.animate(frame(line, line.age + ahead, text(line.line, word)), ahead);

				if (line.halo != null) {
					line.halo.animate(halo(frame(line, line.age + ahead, haloText(line.line))), ahead);
				}
			}

			if (entry.getValue().isEmpty()) {
				players.remove();
			}
		}
	}

	/**
	 * Where a line is at a given age: the whole animation, in one place.
	 *
	 * It fades and swells in over the first ticks, sinks a little under two
	 * blocks across its life while drifting outwards and rolling a few degrees
	 * from one lean to the other, and lets go by fading and swelling slightly.
	 */
	private static LyricDisplay.Frame frame(Floating line, int age, Component text) {
		float progress = Math.min(1f, age / (float) line.life);
		float in = smooth(age / (float) FADE_IN_TICKS);
		float out = smooth((line.life - age) / (float) FADE_OUT_TICKS);
		float visible = Math.min(in, out);

		float scale = line.scale * (0.7f + 0.3f * in) * (1f + 0.12f * (1f - out));
		float fall = 0.75f - 1.9f * progress;
		float drift = line.side * 0.4f * progress;
		float roll = line.side * (-5f + 9f * progress);
		float yaw = line.side * (-18f + 9f * progress);
		int opacity = Math.round(4 + 251 * visible);

		return new LyricDisplay.Frame(text, drift, fall, 0f, yaw, roll, scale, opacity);
	}

	/** The glow copy of a frame: a touch lower and behind, and mostly transparent. */
	private static LyricDisplay.Frame halo(LyricDisplay.Frame frame) {
		int opacity = Math.max(4, Math.round(frame.opacity() * 0.38f));
		return new LyricDisplay.Frame(
			frame.text(),
			frame.x() + 0.035f * frame.scale(),
			frame.y() - 0.035f * frame.scale(),
			frame.z() - 0.02f,
			frame.yawDegrees(),
			frame.rollDegrees(),
			frame.scale() * 1.02f,
			opacity
		);
	}

	private Component haloText(Lyrics.Line line) {
		MusicMessages messages = runtime.messages();
		return messages.render(messages.mini("lyrics.style.glow", null) + MiniText.escape(line.text()));
	}

	private static void remove(Floating line) {
		line.display.remove();

		if (line.halo != null) {
			line.halo.remove();
		}
	}

	private static float smooth(float value) {
		float clamped = Math.max(0f, Math.min(1f, value));
		return clamped * clamped * (3f - 2f * clamped);
	}

	/** Index of the word being sung at a moment; -1 before the first, the word count after the last. */
	private static int wordAt(Lyrics.Line line, long millis) {
		List<Lyrics.Word> words = line.words();

		if (millis >= line.endMillis()) {
			return words.size();
		}

		int index = -1;

		for (int position = 0; position < words.size(); position++) {
			if (words.get(position).startMillis() <= millis) {
				index = position;
			}
		}

		return index;
	}

	/** The line with its sung words bright, the one being sung brightest, the rest waiting dim. */
	private Component text(Lyrics.Line line, int word) {
		MusicMessages messages = runtime.messages();
		String sung = messages.mini("lyrics.style.sung", null);
		String now = messages.mini("lyrics.style.current", null);
		String pending = messages.mini("lyrics.style.pending", null);
		StringBuilder mini = new StringBuilder();
		List<Lyrics.Word> words = line.words();

		for (int position = 0; position < words.size(); position++) {
			if (position > 0) {
				mini.append(' ');
			}

			String style = position < word ? sung : position == word ? now : pending;
			mini.append(style).append(MiniText.escape(words.get(position).text())).append("<reset>");
		}

		return messages.render(mini.toString());
	}

	private void particles(SessionSnapshot snapshot, Cursor cursor) {
		boolean beat = snapshot.beats() != cursor.beats && tick - cursor.lastBurstTick >= 4;
		boolean ambient = tick % 9 == 0 && snapshot.level() > 0.12f;

		if (!beat && !ambient) {
			return;
		}

		if (beat) {
			cursor.lastBurstTick = tick;
		}

		for (UUID listener : snapshot.listeners()) {
			if (!runtime.engine().lyricsVisible(listener)) {
				continue;
			}

			ServerPlayer player = runtime.server().getPlayerList().getPlayer(listener);

			if (player == null) {
				continue;
			}

			if (beat) {
				int count = 2 + Math.round(snapshot.beatStrength() * 5);

				// one burst to each side, out at the edge of the view like the lyrics
				for (float side : new float[] {-1f, 1f}) {
					Vec3 point = around(player, side * (34f + random.nextFloat() * 38f), -4f + random.nextFloat() * 30f, 4.5f + random.nextFloat() * 3.5f);
					MusicCompat.particles(player, ParticleTypes.END_ROD, point.x, point.y, point.z, 0.35f, 0.35f, 0.35f, 0.015f, count);

					if (snapshot.beatStrength() > 0.55f) {
						// count 0: the first spread value is the note's colour
						MusicCompat.particles(player, ParticleTypes.NOTE, point.x, point.y + 0.4, point.z, random.nextFloat(), 0f, 0f, 1f, 0);
					}
				}
			}

			if (ambient) {
				Vec3 point = around(player, random.nextFloat() * 150f - 75f, 18f + random.nextFloat() * 22f, 5f + random.nextFloat() * 4f);
				MusicCompat.particles(player, ParticleTypes.CHERRY_LEAVES, point.x, point.y, point.z, 1.6f, 0.6f, 1.6f, 0f, 1 + Math.round(snapshot.level() * 3));
			}
		}
	}

	/** A point at an angle off the player's line of sight. */
	private static Vec3 around(ServerPlayer player, float yawOffset, float pitchOffset, float distance) {
		float elevation = Math.max(-25f, Math.min(60f, -player.getXRot() + pitchOffset));
		return player.getEyePosition().add(direction(player.getYRot() + yawOffset, elevation).scale(distance));
	}

	/** The game's yaw (0 is south, clockwise from above) and an elevation in degrees, as a unit vector. */
	private static Vec3 direction(float yawDegrees, float elevationDegrees) {
		double yaw = Math.toRadians(yawDegrees);
		double elevation = Math.toRadians(elevationDegrees);
		double flat = Math.cos(elevation);
		return new Vec3(-Math.sin(yaw) * flat, Math.sin(elevation), Math.cos(yaw) * flat);
	}

	void forget(UUID player) {
		floating.remove(player);
		lastPositions.remove(player);
		velocities.remove(player);
		slots.remove(player);
		hearts.remove(player);
	}

	/** Take every line down now: the feature was switched off, or the server is stopping. */
	void clear() {
		for (List<Floating> lines : floating.values()) {
			for (Floating line : lines) {
				remove(line);
			}
		}

		floating.clear();
	}

	/** Take one player's lines down: they switched lyrics off. */
	void clear(UUID player) {
		List<Floating> lines = floating.remove(player);

		if (lines == null) {
			return;
		}

		for (Floating line : lines) {
			remove(line);
		}
	}
}
