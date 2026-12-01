package dev.belikhun.luna.music.api.lyrics;

/**
 * How one reader of in-world lyrics has been moving: the velocity worth
 * betting on when a line is hung for them.
 *
 * Fed one position a tick. It keeps a smoothed velocity (about a second of
 * memory) and the distance covered per tick whatever the direction, and
 * discounts the first by how much of the second went one way. Running
 * straight keeps all of it; pacing about, circling or jittering on the spot
 * keeps almost none, so nobody's lines are hung up the road because they
 * took one step.
 *
 * It also reads a turn: how fast the way they are going is swinging round,
 * kept only as far as it has swung at an even rate over the last second. Somebody rounding a bend has one; somebody weaving does not.
 *
 * No game types, so it can be tested on its own. Not thread safe.
 */
public final class ReaderMotion {
	private static final double SMOOTHING = 0.2;

	/** A smoothed value trails a steady change by this many ticks. */
	private static final double LAG_TICKS = (1 - SMOOTHING) / SMOOTHING;

	/** A step shorter than this (squared, in blocks) has no heading worth reading. */
	private static final double HEADING_SQUARED = 0.05 * 0.05;

	/** No bend is read as tighter than this, in degrees a tick. */
	private static final double MAX_TURN = 5;

	/** A step longer than this (squared, in blocks) is a teleport, not a speed. */
	private static final double TELEPORT_SQUARED = 100;

	private boolean started;
	private double lastX;
	private double lastY;
	private double lastZ;

	private double velocityX;
	private double velocityY;
	private double velocityZ;

	/** Distance covered per tick whatever the direction, smoothed like the velocity. */
	private double pace;

	/** The heading of the last step, as a yaw in degrees, when it had one. */
	private double heading;
	private boolean headed;

	/** Degrees the heading changes a tick, smoothed, and how far each tick's change has strayed from that, squared. */
	private double turn;
	private double unevenness;

	/** One tick's position. */
	public void step(double x, double y, double z) {
		if (!started) {
			started = true;
			lastX = x;
			lastY = y;
			lastZ = z;
			return;
		}

		double stepX = x - lastX;
		double stepY = y - lastY;
		double stepZ = z - lastZ;
		lastX = x;
		lastY = y;
		lastZ = z;

		double lengthSquared = stepX * stepX + stepY * stepY + stepZ * stepZ;

		if (lengthSquared > TELEPORT_SQUARED) {
			velocityX = 0;
			velocityY = 0;
			velocityZ = 0;
			pace = 0;
			turn = 0;
			unevenness = 0;
			headed = false;
			return;
		}

		velocityX += (stepX - velocityX) * SMOOTHING;
		velocityY += (stepY - velocityY) * SMOOTHING;
		velocityZ += (stepZ - velocityZ) * SMOOTHING;
		pace += (Math.sqrt(lengthSquared) - pace) * SMOOTHING;

		if (stepX * stepX + stepZ * stepZ < HEADING_SQUARED) {
			turn *= 1 - SMOOTHING;
			headed = false;
			return;
		}

		double now = Math.toDegrees(Math.atan2(-stepX, stepZ));
		double turned = headed ? wrap(now - heading) : 0;
		heading = now;
		headed = true;
		unevenness += ((turned - turn) * (turned - turn) - unevenness) * SMOOTHING;
		turn += (turned - turn) * SMOOTHING;
	}

	private static double wrap(double degrees) {
		double wrapped = degrees % 360;

		if (wrapped >= 180) {
			wrapped -= 360;
		}

		if (wrapped < -180) {
			wrapped += 360;
		}

		return wrapped;
	}

	/**
	 * The turn worth extrapolating, in degrees of yaw a tick, positive to the
	 * right: the smoothed one, discounted hard when the heading has been
	 * changing in jerks or both ways. Zero for somebody going straight or standing.
	 */
	public double turn() {
		double steady = turn * turn;

		if (steady < 1.0e-6) {
			return 0;
		}

		double even = steady / (steady + 4 * unevenness);
		return Math.max(-MAX_TURN, Math.min(MAX_TURN, turn * even));
	}

	/**
	 * The smoothed velocity is where the reader was heading a few ticks ago;
	 * round a bend that is behind where they are heading now. This is the
	 * angle it has to be turned on by, in radians.
	 */
	private double caughtUp() {
		return Math.toRadians(turn() * LAG_TICKS);
	}

	/**
	 * How much of the smoothed velocity went one way: 1 running straight,
	 * near 0 pacing about or jittering on the spot.
	 */
	private double straightness() {
		if (pace < 0.02) {
			return 0;
		}

		double speed = Math.sqrt(velocityX * velocityX + velocityY * velocityY + velocityZ * velocityZ);
		return Math.min(1, speed / pace);
	}

	/** The velocity worth extrapolating, east, in blocks a tick. */
	public double momentumX() {
		double angle = caughtUp();
		return (velocityX * Math.cos(angle) - velocityZ * Math.sin(angle)) * straightness();
	}

	/** The velocity worth extrapolating, up. */
	public double momentumY() {
		return velocityY * straightness();
	}

	/** The velocity worth extrapolating, south. */
	public double momentumZ() {
		double angle = caughtUp();
		return (velocityX * Math.sin(angle) + velocityZ * Math.cos(angle)) * straightness();
	}
}
