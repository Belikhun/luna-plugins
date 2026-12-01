package dev.belikhun.luna.music.api.lyrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricViewTest {
	/** A full-width line at the default distance and scale: 110 px, 1.5, 6.5 blocks. */
	private static final double WIDE = LyricView.halfAngle(110 * 0.025 * 1.5 / 2, 6.5);
	private static final double SHORT = LyricView.halfAngle(40 * 0.025 * 1.5 / 2, 6.5);
	private static final double ROW = 2 * LyricView.halfAngle(10 * 0.025 * 1.5 / 2, 6.5);

	@Test
	void theDefaultViewIsTheGamesOwn() {
		LyricView.Cone cone = LyricView.cone(70, false, false);

		assertEquals(35, cone.halfHeight(), 1.0e-9);
		// 16:9 at FOV 70 is about 102 degrees across
		assertEquals(51.2, cone.halfWidth(), 0.1);
	}

	@Test
	void sprintingAndFlyingWidenIt() {
		LyricView.Cone standing = LyricView.cone(70, false, false);
		LyricView.Cone sprinting = LyricView.cone(70, true, false);
		LyricView.Cone both = LyricView.cone(70, true, true);

		assertEquals(40.25, sprinting.halfHeight(), 1.0e-9);
		assertTrue(sprinting.halfWidth() > standing.halfWidth());
		assertTrue(both.halfWidth() > sprinting.halfWidth());
		// out of range settings are held to the slider's own
		assertEquals(LyricView.cone(110, false, false), LyricView.cone(400, false, false));
		assertEquals(LyricView.cone(30, false, false), LyricView.cone(1, false, false));
	}

	@Test
	void aLineClearsTheCrosshairAndStaysOnScreen() {
		for (int fov = 60; fov <= 110; fov += 5) {
			for (boolean sprinting : new boolean[] {false, true}) {
				LyricView.Cone cone = LyricView.cone(fov, sprinting, false);

				for (double text : new double[] {SHORT, WIDE}) {
					for (double spread = 0; spread <= 1; spread += 0.25) {
						LyricView.Place place = LyricView.place(cone, text, ROW, 13, spread);
						double half = text * place.shrink();
						String at = "fov " + fov + " sprint " + sprinting + " text " + text + " spread " + spread;

						assertTrue(place.side() - half >= 5.9, "over the crosshair at " + at);
						assertTrue(place.side() + half <= cone.halfWidth() - 3.9, "off screen at " + at);
						assertEquals(1, place.shrink(), 1.0e-9, "shrunk at " + at);
					}
				}
			}
		}
	}

	@Test
	void aNarrowViewShrinksTheLineInsteadOfLosingIt() {
		LyricView.Cone cone = LyricView.cone(30, false, false);
		LyricView.Place place = LyricView.place(cone, WIDE, ROW, 13, 0.5);
		double half = WIDE * place.shrink();

		assertTrue(place.shrink() < 1);
		assertTrue(place.shrink() >= 0.4);
		assertTrue(place.side() + half <= cone.halfWidth() - 3.9, "off screen");
		assertTrue(place.side() - half >= 5.9, "over the crosshair");
	}

	@Test
	void theRiseStaysInsideTheViewToo() {
		LyricView.Cone narrow = LyricView.cone(30, false, false);
		LyricView.Place high = LyricView.place(narrow, SHORT, 3 * ROW, 17, 0.5);
		LyricView.Place low = LyricView.place(narrow, SHORT, 3 * ROW, -9, 0.5);

		assertTrue(high.rise() + 3 * ROW * high.shrink() <= narrow.halfHeight() - 3.9);
		assertTrue(low.rise() >= -narrow.halfHeight() + 3.9);

		// the default view keeps the slots as they were drawn up
		LyricView.Place usual = LyricView.place(LyricView.cone(70, false, false), SHORT, ROW, 13, 0.5);
		assertEquals(13, usual.rise(), 1.0e-9);
	}
}
