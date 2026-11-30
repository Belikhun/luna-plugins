package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.api.string.MiniText;
import dev.belikhun.luna.music.api.lyrics.Lyrics;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;
import dev.belikhun.luna.music.mc.compat.LyricDisplay;
import dev.belikhun.luna.music.mc.compat.MusicCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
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
 * Lines keep the facing they appeared with: the text is hung in the world,
 * not on the screen, so turning your head moves it across your view and
 * walking past shows it from the side. Where it hangs follows the player's
 * movement, not their camera. Each player's momentum is tracked (a smoothed
 * velocity, discounted when their path is erratic), a line is placed around
 * where they will be when it is half sung, and while it lives it is steered
 * part of the way towards wherever that reckoning has moved to, so somebody
 * who stops or turns is not left looking at a line down the road. A line
 * never sinks below the ground under it or below its reader's knees.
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

	/** How far ahead, at most, a moving player's position is reckoned when a line is placed. */
	private static final int MAX_LEAD_TICKS = 40;

	/** No lead longer than this, however fast they go, in blocks. */
	private static final double MAX_LEAD_BLOCKS = 45;

	/** How much of a reckoning's change a living line makes up: 0 hangs still, 1 is glued to the player. */
	private static final double FOLLOW = 0.6;

	/** A line fades early once it has been steered this far from where it was hung. */
	private static final double MAX_TRAVEL_BLOCKS = 56;

	/** A line starts this far above its place and ends this far below it. */
	private static final float FALL_BLOCKS = 0.45f;

	/** A far line is drawn larger to read the same, up to this many times. */
	private static final float MAX_GROWTH = 3f;

	/** How many blocks down the ground is looked for under a line. */
	private static final int GROUND_SCAN = 8;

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

	/** How one player has been moving. */
	private static final class Motion {
		private static final double SMOOTHING = 0.2;

		private Vec3 last;

		/** Blocks per tick, smoothed over the last second or so. */
		private Vec3 velocity = Vec3.ZERO;

		/** Distance covered per tick whatever the direction, smoothed the same way. */
		private double pace;

		private void step(Vec3 now) {
			Vec3 before = last;
			last = now;

			if (before == null) {
				return;
			}

			Vec3 step = now.subtract(before);

			// a teleport is not a speed
			if (step.lengthSqr() > 100) {
				velocity = Vec3.ZERO;
				pace = 0;
				return;
			}

			velocity = velocity.scale(1 - SMOOTHING).add(step.scale(SMOOTHING));
			pace = pace * (1 - SMOOTHING) + step.length() * SMOOTHING;
		}

		/**
		 * The velocity worth extrapolating: the smoothed one, discounted by how
		 * much of the player's recent motion went one way. Running straight keeps
		 * all of it; pacing about or circling on the spot keeps almost none.
		 */
		private Vec3 momentum() {
			if (pace < 0.02) {
				return Vec3.ZERO;
			}

			return velocity.scale(Math.min(1, velocity.length() / pace));
		}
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

		/** Where the entity is: every frame is an offset from here. */
		private final Vec3 anchor;

		/** Where its reader was reckoned to be when it was hung. */
		private final Vec3 reference;

		/** The way it drifts as it ages: sideways, away from the middle of the view. */
		private final Vec3 outwards;

		/** How far from its reader it was hung. */
		private final float distance;
		private final int leadTicks;
		private int life;
		private int age;
		private int nextKeyAge;
		private int shownWord = Integer.MIN_VALUE;

		private Floating(LyricDisplay display, LyricDisplay halo, SessionKey session, UUID request, Lyrics.Line line, float side, float scale, Vec3 anchor, Vec3 reference, Vec3 outwards, float distance, int leadTicks, int life) {
			this.display = display;
			this.halo = halo;
			this.session = session;
			this.request = request;
			this.line = line;
			this.side = side;
			this.scale = scale;
			this.anchor = anchor;
			this.reference = reference;
			this.outwards = outwards;
			this.distance = distance;
			this.leadTicks = leadTicks;
			this.life = life;
		}

		private Floating shown(LyricDisplay display, LyricDisplay halo) {
			return new Floating(display, halo, session, request, line, side, scale, anchor, reference, outwards, distance, leadTicks, life);
		}
	}

	private final MusicRuntime runtime;
	private final Random random = new Random();
	private final Map<SessionKey, Cursor> cursors = new HashMap<>();
	private final Map<UUID, List<Floating>> floating = new HashMap<>();
	private final Map<UUID, Motion> motions = new HashMap<>();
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
			motions.computeIfAbsent(player.getUUID(), ignored -> new Motion()).step(player.position());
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

		Vec3 momentum = momentumOf(listener);
		int life = Math.max(MIN_LIFE_TICKS, Math.min(MAX_LIFE_TICKS, (int) ((line.endMillis() - line.startMillis()) / 50) + LINGER_TICKS + FADE_IN_TICKS));

		// hung around where they will be when the line is half sung, by today's reckoning
		int leadTicks = Math.min(MAX_LEAD_TICKS, life / 2);
		Vec3 lead = lead(momentum, leadTicks);

		// a little further out for someone travelling, so a line is not run straight through
		float distance = settings.distance() + (float) Math.min(6, momentum.length() * 8);
		float yaw = player.getYRot() + yawOffset;

		// only half of a downward (or upward) look is followed: someone watching
		// their feet while they dig still gets their lines up at eye level
		float elevation = Math.max(-10f, Math.min(45f, -player.getXRot() * 0.5f + pitchOffset));
		Vec3 reference = player.getEyePosition().add(lead);
		Vec3 offset = direction(yaw, elevation).scale(distance);
		Vec3 anchor = reference.add(offset);
		Vec3 outwards = direction(player.getYRot() + side * 90f, 0f);

		// turned towards where its reader will stand; it does not follow the camera after that
		Vec3 reader = reference.subtract(anchor);
		double flat = Math.sqrt(reader.x * reader.x + reader.z * reader.z);
		float facingYaw = (float) Math.toDegrees(Math.atan2(-reader.x, reader.z));
		float facingPitch = (float) -Math.toDegrees(Math.atan2(reader.y, flat));

		Floating draft = new Floating(null, null, session, request, line, side, settings.scale(), anchor, reference, outwards, distance, leadTicks, life);
		LyricDisplay halo = null;

		if (settings.glow()) {
			// spawned first so the text proper is drawn after it
			halo = LyricDisplay.spawn(player, anchor.x, anchor.y, anchor.z, facingYaw, facingPitch, settings.lineWidth(), halo(frame(draft, 0, 0, haloText(line), player)));
		}

		LyricDisplay display = LyricDisplay.spawn(player, anchor.x, anchor.y, anchor.z, facingYaw, facingPitch, settings.lineWidth(), frame(draft, 0, 0, text(line, -1), player));
		lines.add(draft.shown(display, halo));
		float scale = settings.scale();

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
				LyricDisplay.Frame target = frame(line, line.age + ahead, ahead, text(line.line, word), player);
				line.display.animate(target, ahead);

				if (line.halo != null) {
					line.halo.animate(halo(frame(line, line.age + ahead, ahead, haloText(line.line), player)), ahead);
				}

				// steered so far that its anchor is nearly out of the client's range: let it go
				double travelled = Math.sqrt(target.x() * target.x() + target.y() * target.y() + target.z() * target.z());

				if (travelled > MAX_TRAVEL_BLOCKS) {
					line.life = Math.min(line.life, line.age + ahead + FADE_OUT_TICKS);
				}
			}

			if (entry.getValue().isEmpty()) {
				players.remove();
			}
		}
	}

	/** How far a momentum carries somebody in a number of ticks, within reason. */
	private static Vec3 lead(Vec3 momentum, int ticks) {
		Vec3 lead = momentum.scale(ticks);

		if (lead.length() > MAX_LEAD_BLOCKS) {
			return lead.normalize().scale(MAX_LEAD_BLOCKS);
		}

		return lead;
	}

	private Vec3 momentumOf(UUID player) {
		Motion motion = motions.get(player);
		return motion == null ? Vec3.ZERO : motion.momentum();
	}

	/**
	 * Where a line is at a given age: the whole animation, in one place.
	 *
	 * It fades and swells in over the first ticks, sinks a little across its
	 * life while drifting outwards and rolling a few degrees from one lean to
	 * the other, and lets go by fading and swelling slightly. Under that, its
	 * place is steered: the reader's position is reckoned again from their
	 * momentum, and the line makes up part of the difference from where it was
	 * hung. It is then kept above the ground and drawn larger the further off
	 * it has ended up.
	 *
	 * @param ahead how many ticks from now the client reaches this frame
	 */
	private LyricDisplay.Frame frame(Floating line, int age, int ahead, Component text, ServerPlayer player) {
		float progress = Math.min(1f, age / (float) line.life);
		float in = smooth(age / (float) FADE_IN_TICKS);
		float out = smooth((line.life - age) / (float) FADE_OUT_TICKS);
		float visible = Math.min(in, out);

		Vec3 momentum = momentumOf(player.getUUID());
		Vec3 eye = player.getEyePosition().add(momentum.scale(ahead));
		Vec3 reckoned = eye.add(lead(momentum, Math.max(0, line.leadTicks - age)));
		Vec3 steer = reckoned.subtract(line.reference).scale(FOLLOW);

		float fall = FALL_BLOCKS - 2f * FALL_BLOCKS * progress;
		Vec3 place = line.anchor
			.add(steer)
			.add(line.outwards.scale(0.4 * progress))
			.add(0, fall, 0);

		float growth = (float) Math.max(1.0, Math.min(MAX_GROWTH, place.distanceTo(eye) / line.distance));
		float scale = line.scale * growth * (0.7f + 0.3f * in) * (1f + 0.12f * (1f - out));

		// its lower edge stays clear of the ground under it, and of its reader's knees
		double lowest = Math.max(groundUnder(player, place), player.getY() + 0.6) + 0.35 + 0.3 * scale;

		if (place.y < lowest) {
			place = new Vec3(place.x, lowest, place.z);
		}

		Vec3 offset = place.subtract(line.anchor);
		float roll = line.side * (-5f + 9f * progress);
		float yaw = line.side * (-18f + 9f * progress);
		int opacity = Math.round(4 + 251 * visible);

		return new LyricDisplay.Frame(text, (float) offset.x, (float) offset.y, (float) offset.z, yaw, roll, scale, opacity, 0f);
	}

	/**
	 * The top of the first solid block under a point, looking a few blocks
	 * down; far below when there is none, or the chunk is not loaded (never
	 * loaded for this).
	 */
	private static double groundUnder(ServerPlayer player, Vec3 point) {
		ServerLevel level = player.serverLevel();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		int x = (int) Math.floor(point.x);
		int z = (int) Math.floor(point.z);
		int top = (int) Math.floor(point.y) + 1;

		for (int y = top; y > top - GROUND_SCAN; y--) {
			cursor.set(x, y, z);

			if (!level.isLoaded(cursor)) {
				break;
			}

			if (!level.getBlockState(cursor).getCollisionShape(level, cursor).isEmpty()) {
				return y + 1.0;
			}
		}

		return -1.0e9;
	}

	/** The glow copy of a frame: just behind and below it, and mostly transparent. */
	private static LyricDisplay.Frame halo(LyricDisplay.Frame frame) {
		int opacity = Math.max(4, Math.round(frame.opacity() * 0.38f));
		return new LyricDisplay.Frame(
			frame.text(),
			frame.x(),
			frame.y(),
			frame.z(),
			frame.yawDegrees(),
			frame.rollDegrees(),
			frame.scale() * 1.02f,
			opacity,
			1f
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
		motions.remove(player);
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
