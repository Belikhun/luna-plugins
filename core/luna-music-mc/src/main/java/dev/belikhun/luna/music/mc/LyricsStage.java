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
 * Lines stay where they appeared and keep the facing they appeared with: the
 * text is hung in the world, not on the screen, so turning your head moves it
 * across your view and walking past shows it from the side. Nothing moves a
 * line after that but its own slow fall.
 *
 * Where it is hung is the prediction. Each player's momentum is tracked (a
 * smoothed velocity, discounted when their path is erratic). Somebody
 * standing gets lines to either side of where they look; somebody travelling
 * gets them to either side of where they are going, around the place they
 * will have reached when the line is half sung, so they move towards it and
 * past it instead of leaving it behind. A line never sinks below the ground
 * under it or below its reader's knees.
 *
 * Particles follow the beat: a small burst to either side on each one, and a
 * few drifting petals while the music is loud. When the lyrics carry the
 * song's measured tempo the bursts land on its grid, downbeats harder;
 * otherwise they follow the engine's ear for the kick drum.
 *
 * Kiai time, the stretch somebody marked as the song's high point, turns it
 * all up: a ring of sparks as it starts, a burst on every beat, more petals,
 * and lines that are larger, brighter and swell with the beat.
 */
final class LyricsStage {
	/**
	 * How it looks, from config.yml.
	 *
	 * @param leadMillis a line appears this much before its first word is sung, so it is read in time
	 * @param voiceDelayMillis how long Simple Voice Chat holds a frame on the client before it is
	 *                         heard (its output buffer, the reorder hold, the sound device). The
	 *                         text travels to the client as fast as the voice does, so the network
	 *                         cancels out and this is all the lyrics have to wait for
	 */
	record Settings(boolean lyrics, boolean particles, long leadMillis, long voiceDelayMillis, float distance, float scale, int lineWidth, boolean glow) {
	}

	/** Where a session's listeners are in the song: what was sent, less what the client still holds. */
	static long heard(SessionSnapshot snapshot, Settings settings) {
		return snapshot.lyricsMillis() - settings.voiceDelayMillis();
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

	/** At this speed (blocks a tick, a brisk walk) lines are arranged wholly around the way of travel, not the look. */
	private static final double HEADING_SPEED = 0.18;

	/** A line starts this far above its place and ends this far below it. */
	private static final float FALL_BLOCKS = 0.45f;

	/** A line hung far ahead of a fast traveller is drawn larger, up to this many times. */
	private static final float MAX_GROWTH = 2.5f;

	/** How many blocks down the ground is looked for under a line. */
	private static final int GROUND_SCAN = 8;

	/** A line sung in kiai is drawn this many times larger. */
	private static final float KIAI_SCALE = 1.18f;

	/** How much a kiai line swells on the beat. */
	private static final float KIAI_PULSE = 0.09f;

	/** Sparks in the ring thrown as kiai begins. */
	private static final int KIAI_RING = 28;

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

		/** The last beat of the measured grid that was answered. */
		private long gridBeat = Long.MIN_VALUE;
		private boolean kiai;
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

		/** The way it drifts as it ages: sideways, away from the middle of the view. */
		private final Vec3 outwards;
		private int life;
		private int age;
		private int nextKeyAge;
		private int shownWord = Integer.MIN_VALUE;

		/** Whether the line is sung in a kiai section: drawn larger, brighter, and swelling on the beat. */
		private boolean kiai;
		private long pulseBeat = Long.MIN_VALUE;

		/** The world tick the last beat was heard on, which the pack's shader counts its flare from. */
		private long beatTick = Long.MIN_VALUE;
		private int shownPhase = -1;

		/** How swollen the next target is, 1 right on a beat falling to 0 before the next. */
		private float pulse;

		private Floating(LyricDisplay display, LyricDisplay halo, SessionKey session, UUID request, Lyrics.Line line, float side, float scale, Vec3 outwards, int life) {
			this.display = display;
			this.halo = halo;
			this.session = session;
			this.request = request;
			this.line = line;
			this.side = side;
			this.scale = scale;
			this.outwards = outwards;
			this.life = life;
		}

		private Floating shown(LyricDisplay display, LyricDisplay halo) {
			Floating shown = new Floating(display, halo, session, request, line, side, scale, outwards, life);
			shown.kiai = kiai;
			return shown;
		}
	}

	/**
	 * The luna-lyrics-fx pack's contract (tools/lyric-shader/SPEC.md): its shaders
	 * restyle text in exactly these colours, and its font draws the glowing pill
	 * behind the word being sung. Only players the proxy reports as holding the
	 * pack are sent any of it; a client without the font would draw the pill's
	 * code points as boxes and wrap the line differently.
	 */
	private record FxPalette(String sung, String current, String pending, String halo, String pill, String aura) {
	}

	private static final FxPalette FX = new FxPalette("#E6D2FE", "#FEFAFE", "#6E5E8E", "#C286FA", "#9A6EF6", "#B28AF6");
	private static final FxPalette FX_KIAI = new FxPalette("#FEE68A", "#FEFAEA", "#8E6E5E", "#FA923E", "#F6762A", "#F6A23E");
	/** The pack's beat markers exist for 16 phases of the world tick, and stop meaning a beat past this age. */
	private static final int BEAT_PHASES = 16;
	private static final int BEAT_REST_TICKS = 12;
	private static final String FX_FONT = "luna:lyric_fx";
	private static final int PILL_ENTER = 0xF530;
	private static final int PILL_CAP_LEFT = 0xF500;
	private static final int PILL_ALIGN = 0xF531;
	/** The font's advance for {@link #PILL_ALIGN}: a cap's width less its 1 px of ink. */
	private static final int PILL_ALIGN_ADVANCE = 15;
	private static final int PILL_CAP_RIGHT = 0xF501;
	private static final int PILL_BAR = 0xF510;
	private static final int PILL_BACK = 0xF520;
	private static final int PILL_BITS = 8;

	private static final java.util.regex.Pattern BOLD = java.util.regex.Pattern.compile("<(?:/?b|/?bold|!b|!bold)(?::[a-z]+)?>", java.util.regex.Pattern.CASE_INSENSITIVE);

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
		long heard = heard(snapshot, settings);
		long now = heard + settings.leadMillis();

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

				boolean kiai = lyrics.kiaiAt(line.startMillis());

				for (UUID listener : snapshot.listeners()) {
					spawn(listener, snapshot.key(), request, line, settings, kiai);
				}
			}
		}

		if (settings.particles()) {
			particles(snapshot, cursor, lyrics == null ? null : lyrics.beatAt(heard), lyrics != null && lyrics.kiaiAt(heard));
		}

		cursor.beats = snapshot.beats();
	}

	private void spawn(UUID listener, SessionKey session, UUID request, Lyrics.Line line, Settings settings, boolean kiai) {
		if (!runtime.engine().lyricsVisible(listener)) {
			return;
		}

		ServerPlayer player = runtime.server().getPlayerList().getPlayer(listener);

		if (player == null) {
			return;
		}

		List<Floating> lines = floating.computeIfAbsent(listener, ignored -> new ArrayList<>());
		boolean fx = runtime.lyricEffects(listener);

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

		// the faster they go, the more the lines are laid out around the way they
		// are going instead of the way they are looking: someone running north
		// while glancing east still meets their lines up the road
		double speed = Math.sqrt(momentum.x * momentum.x + momentum.z * momentum.z);
		float travelling = (float) Math.min(1.0, speed / HEADING_SPEED);
		float heading = speed < 1.0e-4
			? player.getYRot()
			: (float) Math.toDegrees(Math.atan2(-momentum.x, momentum.z));
		float forward = player.getYRot() + travelling * wrapDegrees(heading - player.getYRot());

		// a little further out for someone travelling, so a line is not run straight through
		float distance = settings.distance() + (float) Math.min(6, momentum.length() * 8);
		float yaw = forward + yawOffset;

		// only half of a downward (or upward) look is followed, and less still on
		// the move: someone watching their feet gets their lines up at eye level
		float elevation = Math.max(-10f, Math.min(45f, -player.getXRot() * 0.5f * (1f - travelling) + pitchOffset));
		Vec3 eye = player.getEyePosition();
		Vec3 reference = eye.add(lead);
		Vec3 anchor = reference.add(direction(yaw, elevation).scale(distance));
		Vec3 outwards = direction(forward + side * 90f, 0f);

		// drawn larger when it is hung far up the road, so it reads from here too
		float growth = (float) Math.max(1.0, Math.min(MAX_GROWTH, anchor.distanceTo(eye) / distance));
		// kept without the kiai size: a line can enter or leave kiai while it is sung, and frame() applies it
		float scale = settings.scale() * growth;
		float drawn = scale * (kiai ? KIAI_SCALE : 1f);

		// its lower edge stays clear of the ground under it, and of its reader's knees
		// (the knees they will have there: the reference is an eye position)
		double knees = reference.y - player.getEyeHeight() + 0.6;
		double lowest = Math.max(groundUnder(player, anchor), knees) + 0.35 + 0.3 * drawn;

		if (anchor.y - FALL_BLOCKS < lowest) {
			anchor = new Vec3(anchor.x, lowest + FALL_BLOCKS, anchor.z);
		}

		// turned towards where its reader will stand; it does not follow the camera after that
		Vec3 reader = reference.subtract(anchor);
		double flat = Math.sqrt(reader.x * reader.x + reader.z * reader.z);
		float facingYaw = (float) Math.toDegrees(Math.atan2(-reader.x, reader.z));
		float facingPitch = (float) -Math.toDegrees(Math.atan2(reader.y, flat));

		Floating draft = new Floating(null, null, session, request, line, side, scale, outwards, life);
		draft.kiai = kiai;
		LyricDisplay halo = null;

		if (settings.glow()) {
			// spawned first so the text proper is drawn after it
			halo = LyricDisplay.spawn(player, anchor.x, anchor.y, anchor.z, facingYaw, facingPitch, settings.lineWidth(), halo(frame(draft, 0, haloText(line, -1, kiai, fx, -1))));
		}

		LyricDisplay display = LyricDisplay.spawn(player, anchor.x, anchor.y, anchor.z, facingYaw, facingPitch, settings.lineWidth(), frame(draft, 0, text(line, -1, kiai, fx, -1)));
		lines.add(draft.shown(display, halo));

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
			// re-read each round: the pack can finish loading while a line is up
			boolean fx = runtime.lyricEffects(entry.getKey());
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
					? wordAt(line.line, heard(snapshot, settings))
					: line.line.words().size();

				// a line that starts before kiai and is still sung when it begins joins it (and leaves
				// it the same way); read within the line's own span, so once sung it keeps how it ended
				boolean turned = false;

				if (current && snapshot.lyrics() != null) {
					long at = Math.max(line.line.startMillis(), Math.min(line.line.endMillis(), heard(snapshot, settings)));
					boolean kiai = snapshot.lyrics().kiaiAt(at);
					turned = kiai != line.kiai;
					line.kiai = kiai;

					if (turned) {
						line.pulseBeat = Long.MIN_VALUE;
					}
				}

				// in kiai a line swells on each beat of the measured grid: the beat itself
				// is a target one tick away, and the targets after it let the swell go
				Lyrics.Beat beat = current && line.kiai && snapshot.lyrics() != null
					? snapshot.lyrics().beatAt(heard(snapshot, settings))
					: null;
				boolean struck = false;

				long now = player.serverLevel().getGameTime();

				if (beat != null && beat.index() != line.pulseBeat) {
					struck = line.pulseBeat != Long.MIN_VALUE;
					line.pulseBeat = beat.index();
					// the beat may have landed partway into the tick before this one
					line.beatTick = now - Math.round(beat.phase() * beat.point().beatMillis() / 50.0);
				}

				int beatPhase = beatPhase(line, beat != null, now);

				if (line.age < line.nextKeyAge && word == line.shownWord && !struck && !turned && beatPhase == line.shownPhase) {
					continue;
				}

				int ahead = Math.max(1, Math.min(struck ? 1 : KEY_TICKS, line.life - line.age));

				if (beat == null) {
					line.pulse = 0f;
				} else if (struck) {
					line.pulse = 1f;
				} else {
					double phase = beat.phase() + ahead * 50.0 / beat.point().beatMillis();
					double fallen = 1.0 - Math.min(1.0, phase * 1.6);
					line.pulse = phase >= 1.0 ? 0f : (float) (fallen * fallen);
				}

				line.shownWord = word;
				line.shownPhase = beatPhase;
				line.nextKeyAge = line.age + ahead;
				line.display.animate(frame(line, line.age + ahead, text(line.line, word, line.kiai, fx, beatPhase)), ahead);

				if (line.halo != null) {
					line.halo.animate(halo(frame(line, line.age + ahead, haloText(line.line, word, line.kiai, fx, beatPhase))), ahead);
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
	 * Where a line is at a given age: the whole animation, in one place, and
	 * a function of the line alone. Nothing about its reader enters here, which
	 * is what keeps a hung line still while they move.
	 *
	 * It fades and swells in over the first ticks, sinks a little across its
	 * life (it was hung high enough to clear the ground at its lowest) while drifting
	 * outwards and rolling a few degrees from one lean to the other, and lets
	 * go by fading and swelling slightly. Offsets are in the world's axes.
	 */
	private static LyricDisplay.Frame frame(Floating line, int age, Component text) {
		float progress = Math.min(1f, age / (float) line.life);
		float in = smooth(age / (float) FADE_IN_TICKS);
		float out = smooth((line.life - age) / (float) FADE_OUT_TICKS);
		float visible = Math.min(in, out);

		float scale = line.scale * (line.kiai ? KIAI_SCALE : 1f) * (0.7f + 0.3f * in) * (1f + 0.12f * (1f - out)) * (1f + KIAI_PULSE * line.pulse);
		float fall = FALL_BLOCKS - 2f * FALL_BLOCKS * progress;
		Vec3 drift = line.outwards.scale(0.4 * progress);
		float roll = line.side * (-5f + 9f * progress);
		float yaw = line.side * (-18f + 9f * progress);
		int opacity = Math.round(4 + 251 * visible);

		return new LyricDisplay.Frame(text, (float) drift.x, fall, (float) drift.z, yaw, roll, scale, opacity, 0f);
	}

	private static float wrapDegrees(float degrees) {
		float wrapped = degrees % 360f;

		if (wrapped >= 180f) {
			wrapped -= 360f;
		}

		if (wrapped < -180f) {
			wrapped += 360f;
		}

		return wrapped;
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

	/**
	 * The phase of the last beat for the pack's beat markers, or -1 for the
	 * plain ones: outside kiai, before the first beat, and once the flare is
	 * spent, since a phase left up past 16 ticks would wrap into a false beat.
	 */
	private static int beatPhase(Floating line, boolean beating, long now) {
		if (!beating || !line.kiai || line.beatTick == Long.MIN_VALUE || now - line.beatTick > BEAT_REST_TICKS) {
			return -1;
		}

		return (int) (line.beatTick & (BEAT_PHASES - 1));
	}

	/**
	 * A kiai marker as the pack reads it on a beat of a given phase: the rest
	 * colour with red down one step and the phase in green and blue (contract.json, beat).
	 */
	private static String beat(String rest, int phase) {
		if (phase < 0) {
			return rest;
		}

		int rgb = Integer.parseInt(rest.substring(1), 16);
		int red = (rgb >> 16 & 0xFF) - 4;
		int green = (rgb >> 8 & 0xFF) - 4 * (phase & 3);
		int blue = (rgb & 0xFF) - 4 * (phase >> 2);
		return String.format("#%02X%02X%02X", red, green, blue);
	}

	private Component haloText(Lyrics.Line line, int word, boolean kiai, boolean fx, int phase) {
		MusicMessages messages = runtime.messages();

		if (fx) {
			return messages.render(auraText(line, word, kiai ? FX_KIAI : FX, kiai ? phase : -1));
		}

		return messages.render(style("glow", kiai) + MiniText.escape(line.text()));
	}

	/**
	 * The pill's code points for a word whose glyph advances add up to
	 * {@code advance}: caps, bar pieces by binary width, then the pen brought
	 * back to the word's start, so the line's width never changes.
	 */
	private static String pill(int advance) {
		StringBuilder out = new StringBuilder();
		out.appendCodePoint(PILL_ENTER).appendCodePoint(PILL_CAP_LEFT).appendCodePoint(PILL_ALIGN);
		int ink = advance - 1;

		for (int bit = PILL_BITS - 1; bit >= 0; bit--) {
			if ((ink >> bit & 1) != 0) {
				out.appendCodePoint(PILL_BAR + bit).appendCodePoint(PILL_BACK);
			}
		}

		out.appendCodePoint(PILL_CAP_RIGHT);

		for (int bit = PILL_BITS - 1; bit >= 0; bit--) {
			if ((advance >> bit & 1) != 0) {
				out.appendCodePoint(PILL_BACK + bit);
			}
		}

		return out.toString();
	}

	/**
	 * Empty space {@code advance} px wide in the pill font, from the spaces it
	 * already has: whole caps' worth forward, then back the difference.
	 */
	private static String gap(int advance) {
		int forward = PILL_ALIGN_ADVANCE;
		int steps = (advance + forward - 1) / forward;
		int back = steps * forward - advance;
		StringBuilder out = new StringBuilder();

		for (int step = 0; step < steps; step++) {
			out.appendCodePoint(PILL_ALIGN);
		}

		for (int bit = PILL_BITS - 1; bit >= 0; bit--) {
			if ((back >> bit & 1) != 0) {
				out.appendCodePoint(PILL_BACK + bit);
			}
		}

		return out.toString();
	}

	/**
	 * Whether the word being sung can carry a pill: 2 to 255 px wide, and its run
	 * of syllables joined without a space no wider than the line, since a run the
	 * client has to break mid-word would break somewhere else with a pill in it.
	 */
	private static boolean pillFits(List<Lyrics.Word> words, int word, int lineWidth) {
		int advance = FontWidths.advance(words.get(word).text());

		if (advance < 2 || advance > 255) {
			return false;
		}

		int first = word;
		int last = word;

		while (first > 0 && words.get(first - 1).text().endsWith("-")) {
			first--;
		}

		while (last + 1 < words.size() && words.get(last).text().endsWith("-")) {
			last++;
		}

		int run = 0;

		for (int position = first; position <= last; position++) {
			run += FontWidths.advance(words.get(position).text());
		}

		return run <= lineWidth;
	}

	/**
	 * A word style from messages.yml, its kiai variant when there is one: a
	 * messages.yml written before kiai existed keeps its everyday colours.
	 */
	/**
	 * A word style without bold. Bold draws every glyph a pixel wider, so a bold
	 * word moving through a line changes its width as it is sung, and the client
	 * wraps it again: the last word jumps between rows. Colours only, then.
	 */
	private static String sameWidth(String style) {
		return BOLD.matcher(style).replaceAll("");
	}

	private String style(String name, boolean kiai) {
		MusicMessages messages = runtime.messages();

		if (kiai) {
			String key = "lyrics.style.kiai-" + name;
			String value = messages.mini(key, null);

			if (!value.equals(key)) {
				return value;
			}
		}

		return messages.mini("lyrics.style." + name, null);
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
	/** A line in the pack's marker colours, with the pill behind the word being sung. */
	private Component fxText(Lyrics.Line line, int word, boolean kiai, int phase) {
		FxPalette rest = kiai ? FX_KIAI : FX;
		FxPalette palette = kiai && phase >= 0
			? new FxPalette(beat(rest.sung(), phase), beat(rest.current(), phase), beat(rest.pending(), phase), beat(rest.halo(), phase), beat(rest.pill(), phase), beat(rest.aura(), phase))
			: rest;
		StringBuilder mini = new StringBuilder();
		List<Lyrics.Word> words = line.words();
		int lineWidth = runtime.stageSettings().lineWidth();

		for (int position = 0; position < words.size(); position++) {
			if (position > 0 && !words.get(position - 1).text().endsWith("-")) {
				mini.append(' ');
			}

			String text = words.get(position).text();

			// after the space, right before its word, as the pack's emitter requires;
			// the word is drawn from the pill's font too, which shares its glyph
			// sheet and so its draw call, and is drawn after it (SPEC.md, section 2)
			if (position == word && pillFits(words, word, lineWidth)) {
				mini.append("<font:").append(FX_FONT).append("><").append(palette.pill()).append('>')
					.append(pill(FontWidths.advance(text)))
					.append("<reset>");
				mini.append("<font:").append(FX_FONT).append("><").append(palette.current()).append('>')
					.append(MiniText.escape(text))
					.append("<reset>");
				continue;
			}

			String colour = position < word ? palette.sung() : position == word ? palette.current() : palette.pending();
			mini.append('<').append(colour).append('>').append(MiniText.escape(text)).append("<reset>");
		}

		return runtime.messages().render(mini.toString());
	}

	/**
	 * The halo copy in the pack's markers: every word that can carry a pill gets
	 * an aura before it, which the shader draws as a haze around the whole line.
	 * The word being sung is left out, only its width kept: the displays are
	 * see-through, so nothing decides which of the two is drawn last, and a halo
	 * drawn over the pill turns its word purple.
	 */
	private String auraText(Lyrics.Line line, int word, FxPalette rest, int phase) {
		String halo = beat(rest.halo(), phase);
		String aura = beat(rest.aura(), phase);
		StringBuilder mini = new StringBuilder();
		List<Lyrics.Word> words = line.words();
		int lineWidth = runtime.stageSettings().lineWidth();

		for (int position = 0; position < words.size(); position++) {
			if (position > 0 && !words.get(position - 1).text().endsWith("-")) {
				mini.append(' ');
			}

			String text = words.get(position).text();

			if (position == word && pillFits(words, position, lineWidth)) {
				mini.append("<font:").append(FX_FONT).append('>')
					.append(gap(FontWidths.advance(text)))
					.append("<reset>");
				continue;
			}

			if (pillFits(words, position, lineWidth)) {
				mini.append("<font:").append(FX_FONT).append("><").append(aura).append('>')
					.append(pill(FontWidths.advance(text)))
					.append("<reset>");
			}

			mini.append('<').append(halo).append('>').append(MiniText.escape(text)).append("<reset>");
		}

		return mini.toString();
	}

	private Component text(Lyrics.Line line, int word, boolean kiai, boolean fx, int phase) {
		if (fx) {
			return fxText(line, word, kiai, phase);
		}

		MusicMessages messages = runtime.messages();
		String sung = sameWidth(style("sung", kiai));
		String now = sameWidth(style("current", kiai));
		String pending = sameWidth(style("pending", kiai));
		StringBuilder mini = new StringBuilder();
		List<Lyrics.Word> words = line.words();

		for (int position = 0; position < words.size(); position++) {
			// a syllable ending in a hyphen runs on into the next one: "oh-oh-oh"
			if (position > 0 && !words.get(position - 1).text().endsWith("-")) {
				mini.append(' ');
			}

			String style = position < word ? sung : position == word ? now : pending;
			mini.append(style).append(MiniText.escape(words.get(position).text())).append("<reset>");
		}

		return messages.render(mini.toString());
	}

	/**
	 * @param grid where the song is on its measured beat grid, null when the lyrics carry no tempo
	 * @param kiai whether the song is in a kiai section now
	 */
	private void particles(SessionSnapshot snapshot, Cursor cursor, Lyrics.Beat grid, boolean kiai) {
		boolean beat;
		float strength;

		if (grid != null) {
			// the measured grid: every beat lands, the first of a bar hardest
			beat = grid.index() != cursor.gridBeat && cursor.gridBeat != Long.MIN_VALUE && tick - cursor.lastBurstTick >= 3
				&& snapshot.level() > 0.02f;
			cursor.gridBeat = grid.index();
			strength = grid.downbeat() ? 1f : kiai ? 0.6f : 0.3f;

			// outside kiai the offbeats stay quiet: a burst every beat all song long is noise
			if (beat && !kiai && !grid.downbeat() && grid.inBar() * 2 != grid.point().meter()) {
				beat = false;
			}
		} else {
			beat = snapshot.beats() != cursor.beats && tick - cursor.lastBurstTick >= 4;
			strength = snapshot.beatStrength();
			cursor.gridBeat = Long.MIN_VALUE;
		}

		boolean entered = kiai && !cursor.kiai;
		cursor.kiai = kiai;
		boolean ambient = tick % (kiai ? 4 : 9) == 0 && snapshot.level() > 0.12f;

		if (!beat && !ambient && !entered) {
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

			if (entered) {
				// kiai begins: a ring of sparks thrown outwards at head height
				for (int spoke = 0; spoke < KIAI_RING; spoke++) {
					Vec3 out = direction(spoke * 360f / KIAI_RING, 8f);
					Vec3 point = player.getEyePosition().add(out.scale(3.2));
					// count 0: the spread is a velocity
					MusicCompat.particles(player, ParticleTypes.FIREWORK, point.x, point.y, point.z, (float) out.x, (float) out.y, (float) out.z, 0.28f, 0);
				}
			}

			if (beat) {
				int count = 2 + Math.round(strength * 5) + (kiai ? 3 : 0);

				// one burst to each side, out at the edge of the view like the lyrics
				for (float side : new float[] {-1f, 1f}) {
					Vec3 point = around(player, side * (34f + random.nextFloat() * 38f), -4f + random.nextFloat() * 30f, 4.5f + random.nextFloat() * 3.5f);
					MusicCompat.particles(player, ParticleTypes.END_ROD, point.x, point.y, point.z, 0.35f, 0.35f, 0.35f, kiai ? 0.04f : 0.015f, count);

					if (kiai && strength >= 1f) {
						MusicCompat.particles(player, ParticleTypes.FIREWORK, point.x, point.y, point.z, 0.2f, 0.2f, 0.2f, 0.09f, 6);
					}

					if (strength > 0.55f) {
						// count 0: the first spread value is the note's colour
						MusicCompat.particles(player, ParticleTypes.NOTE, point.x, point.y + 0.4, point.z, random.nextFloat(), 0f, 0f, 1f, 0);
					}
				}
			}

			if (ambient) {
				Vec3 point = around(player, random.nextFloat() * 150f - 75f, 18f + random.nextFloat() * 22f, 5f + random.nextFloat() * 4f);
				MusicCompat.particles(player, ParticleTypes.CHERRY_LEAVES, point.x, point.y, point.z, 1.6f, 0.6f, 1.6f, 0f, 1 + Math.round(snapshot.level() * 3) + (kiai ? 2 : 0));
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
