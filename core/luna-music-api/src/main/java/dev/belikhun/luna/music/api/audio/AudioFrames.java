package dev.belikhun.luna.music.api.audio;

/** The one audio format everything below the decoder speaks. */
public final class AudioFrames {
	/** Simple Voice Chat's rate; Opus's native one. */
	public static final int SAMPLE_RATE = 48_000;

	/** 20 ms at 48 kHz mono: one Opus frame, one voice packet. */
	public static final int FRAME_SAMPLES = 960;

	public static final long FRAME_NANOS = 20_000_000L;

	public static final int FRAME_MILLIS = 20;

	private AudioFrames() {
	}

	/** Scale a frame in place, clipping rather than wrapping. 100 leaves it alone. */
	public static void gain(short[] frame, int percent) {
		if (percent == 100) {
			return;
		}

		float factor = percent / 100f;

		for (int index = 0; index < frame.length; index++) {
			int scaled = Math.round(frame[index] * factor);
			frame[index] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, scaled));
		}
	}
}
