package dev.belikhun.luna.music.api.lyrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReaderMotionTest {
	private static final double SPRINT = 0.28;

	@Test
	void standingHasNoMomentum() {
		ReaderMotion motion = new ReaderMotion();

		for (int tick = 0; tick < 100; tick++) {
			motion.step(10, 64, 10);
		}

		assertEquals(0, motion.momentumX());
		assertEquals(0, motion.momentumY());
		assertEquals(0, motion.momentumZ());
	}

	@Test
	void aSteadyRunIsReadInFull() {
		ReaderMotion motion = new ReaderMotion();

		for (int tick = 0; tick <= 60; tick++) {
			motion.step(tick * SPRINT, 64, 0);
		}

		assertEquals(SPRINT, motion.momentumX(), 1.0e-4);
		assertEquals(0, motion.momentumZ(), 1.0e-9);
	}

	@Test
	void mostOfASprintIsReadHalfASecondIn() {
		ReaderMotion motion = new ReaderMotion();
		motion.step(0, 64, 0);

		for (int tick = 1; tick <= 10; tick++) {
			motion.step(tick * SPRINT, 64, 0);
		}

		assertTrue(motion.momentumX() > SPRINT * 0.85, "momentum " + motion.momentumX());
	}

	@Test
	void aSteadyBendIsReadAsATurn() {
		ReaderMotion motion = new ReaderMotion();
		double x = 0;
		double z = 0;
		double yaw = 0;

		// a circle of 8 blocks' radius at a sprint: 2 degrees a tick, to the right
		for (int tick = 0; tick < 60; tick++) {
			motion.step(x, 64, z);
			yaw += 2;
			x += -Math.sin(Math.toRadians(yaw)) * SPRINT;
			z += Math.cos(Math.toRadians(yaw)) * SPRINT;
		}

		assertEquals(2, motion.turn(), 0.05);

		// and the momentum points the way they are going now, not the way they were
		double heading = Math.toDegrees(Math.atan2(-motion.momentumX(), motion.momentumZ()));
		assertEquals(yaw - 2, heading, 3.0);
		assertTrue(Math.hypot(motion.momentumX(), motion.momentumZ()) > SPRINT * 0.9);
	}

	@Test
	void weavingAndStraightRunsHaveNoTurn() {
		ReaderMotion straight = new ReaderMotion();
		ReaderMotion weaving = new ReaderMotion();
		double x = 0;

		for (int tick = 0; tick <= 60; tick++) {
			straight.step(0, 64, tick * SPRINT);
			// left for five ticks, right for five
			x += (tick / 5 % 2 == 0 ? 0.1 : -0.1);
			weaving.step(x, 64, tick * SPRINT);
		}

		assertEquals(0, straight.turn());
		assertTrue(Math.abs(weaving.turn()) < 0.5, "turn " + weaving.turn());
	}

	@Test
	void jitterOnTheSpotIsNotASpeed() {
		ReaderMotion motion = new ReaderMotion();

		for (int tick = 0; tick < 200; tick++) {
			motion.step(tick % 2 == 0 ? 0.2 : 0, 64, 0);
		}

		assertTrue(Math.abs(motion.momentumX()) < 0.01, "momentum " + motion.momentumX());
	}

	@Test
	void aTeleportIsNotASpeed() {
		ReaderMotion motion = new ReaderMotion();

		for (int tick = 0; tick <= 60; tick++) {
			motion.step(tick * SPRINT, 64, 0);
		}

		motion.step(5000, 64, 0);
		assertEquals(0, motion.momentumX());
	}
}
