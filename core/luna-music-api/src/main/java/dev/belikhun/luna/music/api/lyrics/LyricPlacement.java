package dev.belikhun.luna.music.api.lyrics;

/**
 * Where to hang a line of lyrics so its reader can see it for as long as it
 * is up, although it never moves and they do.
 *
 * The reader is taken to keep going as they are going and looking as they are
 * looking: straight on at the speed they have, or, when they are rounding a
 * bend, on round it, the bend easing off so that a long line's path sweeps
 * through a part of a turn and never coils. Their eye is walked along that
 * path at a few moments across the line's life, and at each one the line has to be in front of them, inside
 * their view with its whole width and height, clear of the crosshair (to one
 * side of it, or wholly above or below it), and not so near that they run
 * through it. Candidates are tried nearest first, and at each distance the
 * slot's own place first, then nearer the middle of the view and further
 * out, higher and lower, and the other side. The first that holds for the
 * whole life wins; when none does, the one that holds longest from the start.
 *
 * Somebody standing still passes with the very first candidate, the slot's
 * place at the usual distance. Somebody running the way they look gets their
 * line far up the road and close to the middle, so that it is beside them, not
 * behind them, as it ends. Somebody running across their look gets it on the
 * side they are coming from, to cross their view as they go.
 *
 * A line that will be far from its reader when it is half sung is drawn
 * larger, up to a limit, so that it has its usual size on screen then, and
 * the search knows it: for somebody coming up to a line it starts smaller
 * than usual and ends larger.
 *
 * Offsets are in the world's axes, angles in degrees, yaw as the game counts
 * it (0 is south, growing to the right). No game types.
 */
public final class LyricPlacement {
	/** How many equal parts of a line's life the reader's path is checked at the ends of. */
	static final int STEPS = 8;

	/** Path pieces walked between two checked moments. */
	private static final int STRIDES = 4;

	/** Ticks after which a bend is taken to have eased to about a third of its rate. */
	static final double TURN_MEMORY = 20;

	/** A line is never nearer its reader than this, in blocks, at any checked moment. */
	private static final double NEAREST = 2.5;

	/** Space kept between a line and the edge of the screen, in degrees. Looser than where a line is first put. */
	private static final double EDGE_GAP = 2;

	/** Space kept between a line and the crosshair. */
	private static final double CROSSHAIR_GAP = 4;

	/** The lowest and highest a line is hung, as an elevation from its reader's eye. */
	private static final double LOWEST = -35;
	private static final double HIGHEST = 65;

	/** Distances tried, as multiples of the usual one. */
	private static final double[] REACH = {1, 1.25, 1.6, 2, 2.5, 3.2, 4, 5, 6.3, 8, 10, 12};

	/** Vertical places tried at each distance: the slot's own, then this share of the half view higher and lower. */
	private static final double[] LIFT = {0, 0.3, -0.3};

	/** Sideways places tried, as multiples of the slot's own angle; negative is the other side. */
	private static final double[] SWING = {1, 0.75, 1.25, 0.5, 1.5, 0.25, 0, -1, -0.75, -1.25, -0.5, -1.5, -0.25};

	private LyricPlacement() {
	}

	/**
	 * Who the line is for.
	 *
	 * @param yaw the way they look
	 * @param elevation degrees their look is above the horizon, negative below
	 * @param velocityX blocks a tick east; the path they are taken to keep to
	 * @param turn degrees of yaw a tick their way of going is swinging round by, positive to the right
	 */
	public record Reader(double yaw, double elevation, double velocityX, double velocityY, double velocityZ, double turn) {
	}

	/**
	 * How large the line is drawn at the usual distance, in blocks.
	 *
	 * @param halfWidth from its middle to either end
	 * @param height from its lower edge, where it is anchored, to its upper one
	 */
	public record Text(double halfWidth, double height) {
	}

	/**
	 * The place chosen.
	 *
	 * @param x blocks east of the reader's eye as the line appears
	 * @param distance how far from the eye that is
	 * @param growth what to multiply the line's size by for how far off it is when half sung
	 * @param shrink what to multiply it by for a view too narrow to hold it, 1 for most
	 * @param visible the share of the line's life, from its start, it is reckoned to stay in view: 1 for all of it
	 */
	public record Spot(double x, double y, double z, double distance, double growth, double shrink, double visible) {
	}

	/**
	 * @param side 1 for a slot to the right of the look, -1 for the left
	 * @param slotRise the vertical angle the slot asks for in a default view
	 * @param spread 0 to 1, where in the slot's sideways range to go
	 * @param distance the usual distance, which somebody standing still gets
	 * @param maxGrowth the most a far line is enlarged
	 * @param floorY the lowest the anchor may be, relative to the eye
	 * @param lifeTicks how long the line has to stay in view
	 */
	public static Spot choose(LyricView.Cone cone, Reader reader, Text text, double side, double slotRise, double spread, double distance, double maxGrowth, double floorY, int lifeTicks) {
		LyricView.Place place = LyricView.place(
			cone,
			LyricView.halfAngle(text.halfWidth(), distance),
			2 * LyricView.halfAngle(text.height() / 2, distance),
			slotRise,
			spread
		);

		double halfWidth = text.halfWidth() * place.shrink();
		double height = text.height() * place.shrink();

		// the view's own axes: right, up and forward, with the head held as it is
		double yaw = Math.toRadians(reader.yaw());
		double pitch = Math.toRadians(reader.elevation());
		double rightX = -Math.cos(yaw);
		double rightZ = -Math.sin(yaw);
		double forwardX = -Math.sin(yaw) * Math.cos(pitch);
		double forwardY = Math.sin(pitch);
		double forwardZ = Math.cos(yaw) * Math.cos(pitch);
		double upX = Math.sin(yaw) * Math.sin(pitch);
		double upY = Math.cos(pitch);
		double upZ = -Math.cos(yaw) * Math.sin(pitch);

		double[][] path = path(reader, lifeTicks);
		Spot best = null;
		int bestHeld = -1;

		for (double reach : REACH) {
			double far = distance * reach;

			for (double lift : LIFT) {
				double elevation = Math.toRadians(Math.max(LOWEST, Math.min(HIGHEST, reader.elevation() + place.rise() + lift * cone.halfHeight())));

				for (double swing : SWING) {
					double around = Math.toRadians(reader.yaw() + side * swing * place.side());
					double x = -Math.sin(around) * Math.cos(elevation) * far;
					double y = Math.max(floorY, Math.sin(elevation) * far);
					double z = Math.cos(around) * Math.cos(elevation) * far;

					// sized for how far off it is when half sung: its usual size on screen then,
					// smaller before for somebody coming up to it, larger for somebody backing away
					double midX = x - path[0][STEPS / 2];
					double midY = y - path[1][STEPS / 2];
					double midZ = z - path[2][STEPS / 2];
					double growth = Math.max(1, Math.min(maxGrowth, Math.sqrt(midX * midX + midY * midY + midZ * midZ) / distance));
					int held = 0;

					for (int step = 0; step <= STEPS; step++) {
						double offX = x - path[0][step];
						double offY = y - path[1][step];
						double offZ = z - path[2][step];
						double across = offX * rightX + offZ * rightZ;
						double above = offX * upX + offY * upY + offZ * upZ;
						double ahead = offX * forwardX + offY * forwardY + offZ * forwardZ;
						double away = Math.sqrt(offX * offX + offY * offY + offZ * offZ);

						if (!seen(cone, across, above, ahead, away, halfWidth * growth, height * growth)) {
							break;
						}

						held++;
					}

					if (held > bestHeld) {
						bestHeld = held;
						best = new Spot(x, y, z, Math.sqrt(x * x + y * y + z * z), growth, place.shrink(), held / (double) (STEPS + 1));
					}

					if (held > STEPS) {
						return best;
					}
				}
			}
		}

		return best;
	}

	/**
	 * Where the reader's eye is reckoned to be at each checked moment of a
	 * line's life, relative to where it is now: east, up and south, one entry
	 * a moment. The heading swings by the reader's turn, less each tick.
	 */
	static double[][] path(Reader reader, int lifeTicks) {
		double[][] path = new double[3][STEPS + 1];
		double stride = lifeTicks / (double) (STEPS * STRIDES);
		double x = 0;
		double z = 0;

		for (int piece = 1; piece <= STEPS * STRIDES; piece++) {
			// the heading halfway through the piece
			double ticks = (piece - 0.5) * stride;
			double swung = Math.toRadians(reader.turn() * TURN_MEMORY * (1 - Math.exp(-ticks / TURN_MEMORY)));
			x += (reader.velocityX() * Math.cos(swung) - reader.velocityZ() * Math.sin(swung)) * stride;
			z += (reader.velocityX() * Math.sin(swung) + reader.velocityZ() * Math.cos(swung)) * stride;

			if (piece % STRIDES == 0) {
				int step = piece / STRIDES;
				path[0][step] = x;
				path[1][step] = reader.velocityY() * piece * stride;
				path[2][step] = z;
			}
		}

		return path;
	}

	/**
	 * Whether a line at a place in the view's own axes is wholly on screen,
	 * off the crosshair and not too near.
	 */
	static boolean seen(LyricView.Cone cone, double across, double above, double ahead, double away, double halfWidth, double height) {
		if (ahead <= 0 || away < NEAREST) {
			return false;
		}

		double side = Math.abs(Math.toDegrees(Math.atan2(across, ahead)));
		double rise = Math.toDegrees(Math.atan2(above, ahead));
		double wide = Math.toDegrees(Math.atan2(halfWidth, away));
		double tall = Math.toDegrees(Math.atan2(height, away));

		boolean onScreen = side + wide <= cone.halfWidth() - EDGE_GAP
			&& rise + tall <= cone.halfHeight() - EDGE_GAP
			&& rise >= -cone.halfHeight() + EDGE_GAP;
		boolean clear = side - wide >= CROSSHAIR_GAP
			|| rise >= CROSSHAIR_GAP
			|| rise + tall <= -CROSSHAIR_GAP;
		return onScreen && clear;
	}
}
