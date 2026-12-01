package dev.belikhun.luna.music.api.lyrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricPlacementTest {
	private static final double DISTANCE = 6.5;
	private static final double SPRINT = 0.28;
	private static final double WALK = 0.216;
	private static final double FLOOR = -0.2;

	/** A full-width line at the default scale (110 px at 1.5), one row and two. */
	private static final LyricPlacement.Text WIDE = new LyricPlacement.Text(110 * 0.025 * 1.5 / 2, 2 * 10 * 0.025 * 1.5);
	private static final LyricPlacement.Text SHORT = new LyricPlacement.Text(40 * 0.025 * 1.5 / 2, 10 * 0.025 * 1.5);

	/** The stage's four slots: side and rise. */
	private static final double[][] SLOTS = {{-1, 13}, {1, 15}, {-1, -7}, {1, -5}};

	private static LyricPlacement.Spot choose(LyricView.Cone cone, LyricPlacement.Reader reader, LyricPlacement.Text text, double[] slot, int life) {
		return LyricPlacement.choose(cone, reader, text, slot[0], slot[1], 0.5, DISTANCE, 4, FLOOR, life);
	}

	/**
	 * Whether a spot is in front of a level-headed reader and inside their view at every tick
	 * of a line's life, worked out here from the reader's yaw alone.
	 */
	private static void assertInViewThroughout(LyricView.Cone cone, LyricPlacement.Reader reader, LyricPlacement.Spot spot, int life, String what) {
		double yaw = Math.toRadians(reader.yaw());
		double walkedX = 0;
		double walkedZ = 0;

		for (int tick = 0; tick <= life; tick++) {
			if (tick > 0) {
				// a tick along the bend, which eases off as the placement says it does
				double swung = Math.toRadians(reader.turn() * LyricPlacement.TURN_MEMORY * (1 - Math.exp(-(tick - 0.5) / LyricPlacement.TURN_MEMORY)));
				walkedX += reader.velocityX() * Math.cos(swung) - reader.velocityZ() * Math.sin(swung);
				walkedZ += reader.velocityX() * Math.sin(swung) + reader.velocityZ() * Math.cos(swung);
			}

			double x = spot.x() - walkedX;
			double y = spot.y() - reader.velocityY() * tick;
			double z = spot.z() - walkedZ;
			double ahead = -Math.sin(yaw) * x + Math.cos(yaw) * z;
			double across = -Math.cos(yaw) * x - Math.sin(yaw) * z;
			String at = what + " at tick " + tick;

			assertTrue(ahead > 0, "behind the reader, " + at);
			assertTrue(Math.abs(Math.toDegrees(Math.atan2(across, ahead))) < cone.halfWidth(), "off to the side, " + at);
			assertTrue(Math.abs(Math.toDegrees(Math.atan2(y, ahead))) < cone.halfHeight(), "off the top or bottom, " + at);
			assertTrue(Math.sqrt(x * x + y * y + z * z) > 2, "run through, " + at);
		}
	}

	@Test
	void standingStillIsTheSlotAtTheUsualDistance() {
		LyricView.Cone cone = LyricView.cone(70, false, false);

		for (double yaw : new double[] {0, 75, -140}) {
			LyricPlacement.Reader reader = new LyricPlacement.Reader(yaw, 0, 0, 0, 0, 0);

			for (LyricPlacement.Text text : new LyricPlacement.Text[] {WIDE, SHORT}) {
				// the upper slots; the lower ones are lifted by the floor
				for (double[] slot : new double[][] {SLOTS[0], SLOTS[1]}) {
					LyricView.Place place = LyricView.place(cone, LyricView.halfAngle(text.halfWidth(), DISTANCE), 2 * LyricView.halfAngle(text.height() / 2, DISTANCE), slot[1], 0.5);
					LyricPlacement.Spot spot = choose(cone, reader, text, slot, 100);
					double around = Math.toRadians(yaw + slot[0] * place.side());
					double up = Math.toRadians(place.rise());

					assertEquals(-Math.sin(around) * Math.cos(up) * DISTANCE, spot.x(), 1.0e-9);
					assertEquals(Math.sin(up) * DISTANCE, spot.y(), 1.0e-9);
					assertEquals(Math.cos(around) * Math.cos(up) * DISTANCE, spot.z(), 1.0e-9);
					assertEquals(DISTANCE, spot.distance(), 1.0e-9);
					assertEquals(1, spot.growth(), 1.0e-9);
					assertEquals(1, spot.shrink());
					assertEquals(1, spot.visible());
				}
			}
		}
	}

	@Test
	void standingStillKeepsTheLowerSlotsBesideTheLookToo() {
		LyricView.Cone cone = LyricView.cone(70, false, false);
		LyricPlacement.Reader reader = new LyricPlacement.Reader(0, 0, 0, 0, 0, 0);

		for (double[] slot : new double[][] {SLOTS[2], SLOTS[3]}) {
			LyricPlacement.Spot spot = choose(cone, reader, WIDE, slot, 100);

			assertEquals(1, spot.visible());
			assertEquals(1, spot.growth(), 1.0e-9);
			assertEquals(FLOOR, spot.y(), 1.0e-9);
			// yaw 0 looks south, and its right is west
			assertTrue(spot.x() * slot[0] < 0, "on the slot's own side");
		}
	}

	@Test
	void sprintingStraightKeepsTheLineInViewForItsWholeLife() {
		LyricView.Cone cone = LyricView.cone(70, true, false);
		// looking and running south
		LyricPlacement.Reader reader = new LyricPlacement.Reader(0, 0, 0, 0, SPRINT, 0);

		for (int life : new int[] {40, 80, 120}) {
			for (LyricPlacement.Text text : new LyricPlacement.Text[] {WIDE, SHORT}) {
				for (double[] slot : SLOTS) {
					LyricPlacement.Spot spot = choose(cone, reader, text, slot, life);
					String what = "life " + life + " slot " + slot[0] + "/" + slot[1] + " half width " + text.halfWidth();

					assertEquals(1, spot.visible(), what);
					assertInViewThroughout(cone, reader, spot, life, what);
					// up the road, further than they will run
					assertTrue(spot.z() > SPRINT * life, what);
				}
			}
		}
	}

	@Test
	void walkingStraightNeedsLessRoadThanSprinting() {
		LyricPlacement.Spot walked = choose(LyricView.cone(70, false, false), new LyricPlacement.Reader(0, 0, 0, 0, WALK, 0), WIDE, SLOTS[0], 80);
		LyricPlacement.Spot sprinted = choose(LyricView.cone(70, true, false), new LyricPlacement.Reader(0, 0, 0, 0, SPRINT, 0), WIDE, SLOTS[0], 80);

		assertEquals(1, walked.visible());
		assertTrue(walked.distance() <= sprinted.distance());
		assertTrue(walked.distance() > DISTANCE);
	}

	@Test
	void runningNorthWhileLookingEastKeepsTheLineInView() {
		LyricView.Cone cone = LyricView.cone(70, true, false);
		// yaw -90 looks east; north is -z
		LyricPlacement.Reader reader = new LyricPlacement.Reader(-90, 0, 0, 0, -SPRINT, 0);

		for (int life : new int[] {40, 80}) {
			for (double[] slot : SLOTS) {
				LyricPlacement.Spot spot = choose(cone, reader, WIDE, slot, life);
				String what = "life " + life + " slot " + slot[0] + "/" + slot[1];

				assertEquals(1, spot.visible(), what);
				assertInViewThroughout(cone, reader, spot, life, what);
				// in the east, where they look, and north of them, where they are going
				assertTrue(spot.x() > 0, what);
				assertTrue(spot.z() < 0, what);
			}
		}
	}

	@Test
	void aSteadyBendIsFollowedRoundAndNeverCoils() {
		// running south, bending right (towards west, -x) at 2 degrees a tick
		LyricPlacement.Reader bending = new LyricPlacement.Reader(0, 0, 0, 0, SPRINT, 2);
		double[][] path = LyricPlacement.path(bending, 200);
		double[][] straight = LyricPlacement.path(new LyricPlacement.Reader(0, 0, 0, 0, SPRINT, 0), 200);
		int last = LyricPlacement.STEPS;

		assertEquals(SPRINT * 200, straight[2][last], 1.0e-9);
		assertEquals(0, straight[0][last], 1.0e-9);

		// 2 degrees a tick easing off over 20 ticks comes to 40 degrees in all, however long the line
		assertTrue(path[0][last] < -20, "swept west: " + path[0][last]);
		assertTrue(path[2][last] > 35, "still mostly south: " + path[2][last]);
		double finalHeading = Math.toDegrees(Math.atan2(-(path[0][last] - path[0][last - 1]), path[2][last] - path[2][last - 1]));
		assertEquals(40, finalHeading, 1.0);

		LyricView.Cone cone = LyricView.cone(70, true, false);

		for (int life : new int[] {40, 80}) {
			for (double[] slot : SLOTS) {
				LyricPlacement.Spot spot = choose(cone, bending, WIDE, slot, life);
				LyricPlacement.Spot ahead = choose(cone, new LyricPlacement.Reader(0, 0, 0, 0, SPRINT, 0), WIDE, slot, life);
				String what = "life " + life + " slot " + slot[0] + "/" + slot[1];

				assertEquals(1, spot.visible(), what);
				assertInViewThroughout(cone, bending, spot, life, what);

				// hung where the bend leads, west of where a straight run would put it
				if (life == 80) {
					assertTrue(spot.x() < ahead.x(), what + ": " + spot.x() + " against " + ahead.x());
				}
			}
		}
	}

	@Test
	void whenNothingLastsTheLongestStartWins() {
		LyricView.Cone cone = LyricView.cone(70, false, false);
		// an elytra's pace across the look: nothing in reach stays on screen for ten seconds
		LyricPlacement.Reader reader = new LyricPlacement.Reader(-90, 0, 0, 0, -1.6, 0);
		LyricPlacement.Spot spot = choose(cone, reader, WIDE, SLOTS[0], 200);

		assertTrue(spot.visible() < 1);
		assertTrue(spot.visible() > 0);
		assertTrue(spot.z() < 0, "still on the side they are flying to");
	}
}
