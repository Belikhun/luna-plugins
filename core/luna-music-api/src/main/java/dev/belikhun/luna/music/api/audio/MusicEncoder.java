package dev.belikhun.luna.music.api.audio;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import dev.belikhun.luna.core.api.logging.LunaLogger;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * An Opus encoder tuned for music instead of speech.
 *
 * Simple Voice Chat's own {@code createEncoder} never sets a bitrate, so it runs
 * at the library's automatic one (about 51 kbps mono) with in-band FEC and a 5%
 * loss estimate: right for a microphone on a bad link, wrong for music on the
 * server's own network. The API offers no knobs, but accepts any
 * {@link OpusEncoder}, and Concentus ships inside the voicechat jar, so the
 * encoder is built directly. Reflection rather than a compile-time reference,
 * because the classes live in the mod, not in voicechat-api: a build that moved
 * them degrades to the stock encoder instead of failing to load.
 *
 * Same construction as luna-tv's HighQualityEncoder, which found these settings.
 */
public final class MusicEncoder implements OpusEncoder {
	private static final String CONCENTUS = "de.maxhenkel.voicechat.concentus.";

	/** Highest complexity: pure-Java Opus at one stream per session can afford it. */
	private static final int COMPLEXITY = 10;

	private final Object encoder;
	private final Method encode;
	private final byte[] buffer = new byte[4096];

	private volatile boolean closed;

	private MusicEncoder(Object encoder, Method encode) {
		this.encoder = encoder;
		this.encode = encode;
	}

	/**
	 * The tuned encoder, or voice chat's own in audio mode when Concentus is not
	 * where it is expected to be.
	 */
	public static OpusEncoder create(VoicechatApi api, LunaLogger logger, int bitrate) {
		try {
			ClassLoader loader = OpusEncoder.class.getClassLoader();
			Class<?> encoderType = Class.forName(CONCENTUS + "OpusEncoder", true, loader);
			Class<?> applicationType = Class.forName(CONCENTUS + "OpusApplication", true, loader);
			Class<?> bandwidthType = Class.forName(CONCENTUS + "OpusBandwidth", true, loader);
			Class<?> signalType = Class.forName(CONCENTUS + "OpusSignal", true, loader);

			Constructor<?> constructor = encoderType.getConstructor(int.class, int.class, applicationType);
			Object built = constructor.newInstance(AudioFrames.SAMPLE_RATE, 1, enumOf(applicationType, "OPUS_APPLICATION_AUDIO"));

			encoderType.getMethod("setBitrate", int.class).invoke(built, bitrate);
			encoderType.getMethod("setComplexity", int.class).invoke(built, COMPLEXITY);
			encoderType.getMethod("setUseVBR", boolean.class).invoke(built, true);
			encoderType.getMethod("setUseConstrainedVBR", boolean.class).invoke(built, false);
			encoderType.getMethod("setUseInbandFEC", boolean.class).invoke(built, false);
			encoderType.getMethod("setPacketLossPercent", int.class).invoke(built, 0);
			encoderType.getMethod("setMaxBandwidth", bandwidthType).invoke(built, enumOf(bandwidthType, "OPUS_BANDWIDTH_FULLBAND"));
			encoderType.getMethod("setBandwidth", bandwidthType).invoke(built, enumOf(bandwidthType, "OPUS_BANDWIDTH_FULLBAND"));
			encoderType.getMethod("setSignalType", signalType).invoke(built, enumOf(signalType, "OPUS_SIGNAL_MUSIC"));

			// DTX stops sending in quiet passages, which a listener hears as dropouts
			encoderType.getMethod("setUseDTX", boolean.class).invoke(built, false);

			Method encode = encoderType.getMethod("encode",
				short[].class, int.class, int.class, byte[].class, int.class, int.class);

			return new MusicEncoder(built, encode);
		} catch (Throwable throwable) {
			logger.warn("Không dựng được bộ mã hoá Opus cho nhạc (" + throwable + "), dùng bộ mặc định của voice chat.");
			return api.createEncoder(OpusEncoderMode.AUDIO);
		}
	}

	private static Object enumOf(Class<?> type, String name) throws Exception {
		return type.getField(name).get(null);
	}

	@Override
	public byte[] encode(short[] samples) {
		if (closed) {
			return new byte[0];
		}

		try {
			int written = (int) encode.invoke(encoder, samples, 0, AudioFrames.FRAME_SAMPLES, buffer, 0, buffer.length);

			if (written <= 0) {
				return new byte[0];
			}

			byte[] packet = new byte[written];
			System.arraycopy(buffer, 0, packet, 0, written);
			return packet;
		} catch (Throwable throwable) {
			return new byte[0];
		}
	}

	@Override
	public void resetState() {
		if (closed) {
			return;
		}

		try {
			encoder.getClass().getMethod("resetState").invoke(encoder);
		} catch (Throwable ignored) {
			// not worth ending a stream over
		}
	}

	@Override
	public boolean isClosed() {
		return closed;
	}

	@Override
	public void close() {
		closed = true;
	}
}
