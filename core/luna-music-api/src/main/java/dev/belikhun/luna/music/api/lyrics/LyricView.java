package dev.belikhun.luna.music.api.lyrics;

/**
 * What a reader can see, as far as a server can tell, and where in it a line
 * of lyrics belongs.
 *
 * The client never says what its field of view is set to, so it is reckoned:
 * a vertical angle (the game's FOV slider, 70 unless the player says
 * otherwise), widened the way the game widens it for sprinting and flying,
 * and a 16:9 window for the horizontal one. A line then goes to one side of
 * the middle: far enough out that its near end clears the crosshair, far
 * enough in that its far end is on screen, and never past the part of the
 * view where the picture is stretched. When a view is too narrow to hold the
 * line beside the crosshair at all (a low FOV, a long line) the line is drawn
 * smaller instead.
 *
 * Angles are degrees throughout. No game types, so it can be tested on its own.
 */
public final class LyricView {
	public static final int MIN_FOV = 30;
	public static final int MAX_FOV = 110;
	public static final int DEFAULT_FOV = 70;

	/** Width over height of the window assumed for every player. */
	static final double ASPECT = 16.0 / 9.0;

	/** What the game multiplies the FOV by while sprinting, with FOV effects at their default. */
	static final double SPRINT_WIDENING = 1.15;

	/** The same for creative flight. */
	static final double FLIGHT_WIDENING = 1.1;

	/** Past this the tangent runs away; the game's own projection is unusable long before. */
	private static final double WIDEST = 140;

	/** Clear space between the crosshair and the near end of a line. */
	private static final double CROSSHAIR_GAP = 6;

	/** Clear space between a line and the edge of the screen. */
	private static final double EDGE_GAP = 4;

	/** A line's middle goes no further out than this share of the half view. */
	private static final double OUTER_SHARE = 0.7;

	/** A line too wide for its view is drawn no smaller than this. */
	private static final double SMALLEST = 0.4;

	/** The half height the slots' vertical angles were chosen for. */
	private static final double SLOT_HALF_HEIGHT = 35;

	private LyricView() {
	}

	/**
	 * The view to either side of and above and below its middle.
	 *
	 * @param halfWidth degrees from the middle of the screen to its left or right edge
	 * @param halfHeight degrees from the middle to the top or bottom edge
	 */
	public record Cone(double halfWidth, double halfHeight) {
	}

	/**
	 * Where a line goes in a view.
	 *
	 * @param side degrees off the middle of the view, always positive: the caller picks left or right
	 * @param rise degrees above the middle of the view for the line's lower edge, negative below
	 * @param shrink what to multiply the line's size by so it fits, 1 when it already does
	 */
	public record Place(double side, double rise, double shrink) {
	}

	/**
	 * The view of a player whose FOV slider is at a given value.
	 *
	 * @param fov the vertical field of view in degrees, as the game's slider counts it
	 */
	public static Cone cone(double fov, boolean sprinting, boolean flying) {
		double vertical = Math.max(MIN_FOV, Math.min(MAX_FOV, fov));

		if (sprinting) {
			vertical *= SPRINT_WIDENING;
		}

		if (flying) {
			vertical *= FLIGHT_WIDENING;
		}

		vertical = Math.min(WIDEST, vertical);
		double halfHeight = vertical / 2;
		double halfWidth = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(halfHeight)) * ASPECT));
		return new Cone(halfWidth, halfHeight);
	}

	/** The angle something spans to one side when seen square on: half its size, at a distance. */
	public static double halfAngle(double halfSize, double distance) {
		return Math.toDegrees(Math.atan2(halfSize, distance));
	}

	/**
	 * Choose a line's place.
	 *
	 * @param textHalfWidth the angle from the line's middle to either end
	 * @param textHeight the angle from the line's lower edge to its upper one
	 * @param slotRise the vertical angle the line's slot asks for, in a default view
	 * @param spread 0 to 1, where between the innermost and outermost allowed side to go
	 */
	public static Place place(Cone cone, double textHalfWidth, double textHeight, double slotRise, double spread) {
		double shrink = 1;
		double half = textHalfWidth;
		double inner = half + CROSSHAIR_GAP;
		double outer = Math.min(cone.halfWidth() - half - EDGE_GAP, cone.halfWidth() * OUTER_SHARE);

		if (outer < inner) {
			// no room beside the crosshair at this size: the largest that fits, small angles being near enough linear
			double room = cone.halfWidth() - CROSSHAIR_GAP - EDGE_GAP;
			shrink = Math.max(SMALLEST, Math.min(1, room / (2 * textHalfWidth)));
			half = textHalfWidth * shrink;
			inner = half + CROSSHAIR_GAP;
			outer = Math.min(cone.halfWidth() - half - EDGE_GAP, cone.halfWidth() * OUTER_SHARE);
		}

		double side = outer <= inner
			// still too wide at its smallest: on screen comes before clear of the crosshair
			? Math.max(outer, half * 0.5)
			// the outer part of the range, so a short line does not crowd the middle
			: inner + (outer - inner) * (0.45 + 0.55 * Math.max(0, Math.min(1, spread)));

		// a taller or shorter view moves the slots with it, within reason
		double scaled = slotRise * Math.min(1.3, cone.halfHeight() / SLOT_HALF_HEIGHT);
		double highest = cone.halfHeight() - textHeight * shrink - EDGE_GAP;
		double lowest = -cone.halfHeight() + EDGE_GAP;
		double rise = Math.max(lowest, Math.min(highest, scaled));
		return new Place(side, rise, shrink);
	}
}
