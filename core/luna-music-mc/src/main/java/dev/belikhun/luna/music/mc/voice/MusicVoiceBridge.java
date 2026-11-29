package dev.belikhun.luna.music.mc.voice;

import de.maxhenkel.voicechat.api.VoicechatServerApi;
import dev.belikhun.luna.music.api.MusicEngine;

/**
 * Where voice chat and the engine meet, whichever arrives first.
 *
 * Voice chat builds its plugin itself and starts its server alongside the
 * game's, which may be before or after luna-music's runtime exists; so both
 * sides check in here and whoever comes second makes the introduction.
 */
public final class MusicVoiceBridge {
	private static volatile VoicechatServerApi api;
	private static volatile MusicEngine engine;

	private MusicVoiceBridge() {
	}

	public static synchronized void attach(MusicEngine next) {
		engine = next;

		if (api != null) {
			next.voiceStarted(api);
		}
	}

	public static synchronized void detach(MusicEngine previous) {
		if (engine == previous) {
			engine = null;
		}
	}

	static synchronized void voiceStarted(VoicechatServerApi started) {
		api = started;
		MusicEngine current = engine;

		if (current != null) {
			current.voiceStarted(started);
		}
	}

	static synchronized void voiceStopped() {
		api = null;
		MusicEngine current = engine;

		if (current != null) {
			current.voiceStopped();
		}
	}

	static MusicEngine engine() {
		return engine;
	}
}
