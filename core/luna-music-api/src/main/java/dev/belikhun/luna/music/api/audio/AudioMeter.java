package dev.belikhun.luna.music.api.audio;

/**
 * Loudness and beats of what is playing, measured on the frames as they leave
 * for voice chat. It is what lets visuals move with the music without anybody
 * analysing the file ahead of time.
 *
 * A beat is a jump in bass energy: the frame's low end (a one-pole filter at
 * roughly 150 Hz, where kick drums live) against its own average over the last
 * second or so. A refractory gap keeps one kick from counting twice. Crude next
 * to real onset detection, and exactly enough to make particles land on the
 * drum.
 *
 * Written by the pump thread only; everything exposed is volatile for readers.
 */
public final class AudioMeter {
	/** One-pole low-pass coefficient for about 150 Hz at 48 kHz. */
	private static final float BASS_ALPHA = 0.0193f;

	/** How fast the running bass average follows: about a second of frames. */
	private static final float AVERAGE_ALPHA = 0.03f;

	/** Bass energy this many times its average is a beat. */
	private static final float BEAT_RATIO = 1.45f;

	/** Below this the music is too quiet for a "beat" to mean anything. */
	private static final float BEAT_FLOOR = 0.00015f;

	/** Frames between two beats at the least: 240 ms, i.e. 250 BPM. */
	private static final int REFRACTORY_FRAMES = 12;

	private float bassState;
	private float bassAverage;
	private int sinceBeat = REFRACTORY_FRAMES;

	private volatile float level;
	private volatile int beats;
	private volatile float beatStrength;

	/** Feed one frame, before any volume is applied to it. */
	public void process(short[] frame) {
		double sum = 0;
		double bassSum = 0;
		float state = bassState;

		for (short sample : frame) {
			float value = sample / 32768f;
			state += BASS_ALPHA * (value - state);
			sum += value * value;
			bassSum += state * state;
		}

		bassState = state;

		float rms = (float) Math.sqrt(sum / frame.length);
		float bass = (float) (bassSum / frame.length);

		// loudnorm puts music around -16 LUFS, an RMS near 0.16; scale so a full mix reads near 1
		float target = Math.min(1f, rms * 4f);
		level += (target - level) * 0.25f;

		sinceBeat++;

		if (sinceBeat >= REFRACTORY_FRAMES && bass > BEAT_FLOOR && bass > bassAverage * BEAT_RATIO) {
			sinceBeat = 0;
			beatStrength = Math.min(1f, bass / Math.max(BEAT_FLOOR, bassAverage) / 4f);
			beats++;
		}

		bassAverage += (bass - bassAverage) * AVERAGE_ALPHA;
	}

	/** Smoothed loudness, 0 (silence) to 1 (a full mix). */
	public float level() {
		return level;
	}

	/** How many beats have been counted; a reader acts when this changes. */
	public int beats() {
		return beats;
	}

	/** How hard the last beat hit, 0 to 1. */
	public float beatStrength() {
		return beatStrength;
	}

	public void reset() {
		bassState = 0;
		bassAverage = 0;
		sinceBeat = REFRACTORY_FRAMES;
		level = 0;
	}
}
