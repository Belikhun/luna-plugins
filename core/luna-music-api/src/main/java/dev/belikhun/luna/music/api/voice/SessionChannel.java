package dev.belikhun.luna.music.api.voice;

import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.music.api.audio.MusicEncoder;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One session's way into players' ears: a single static voice channel whose
 * targets are that session's listeners.
 *
 * Static, so it sounds the same wherever a listener stands, which is what a
 * radio is. One channel with many targets means each frame is encoded once and
 * handed to voice chat once, however many people listen.
 *
 * Group isolation is bypassed: a listener in an isolated voice group must still
 * hear the radio while their group plays nothing, and their own group's session
 * targets only its members anyway.
 */
public final class SessionChannel {
	/** Volume category id; each client gets a slider under this name. */
	public static final String CATEGORY = "lunamusic";

	private final StaticAudioChannel channel;
	private final OpusEncoder encoder;
	private final Map<UUID, VoicechatConnection> targets = new HashMap<>();

	private SessionChannel(StaticAudioChannel channel, OpusEncoder encoder) {
		this.channel = channel;
		this.encoder = encoder;
	}

	/** Null when voice chat refused to make a channel. */
	public static SessionChannel open(VoicechatServerApi api, LunaLogger logger, int bitrate) {
		StaticAudioChannel channel = api.createStaticAudioChannel(UUID.randomUUID());

		if (channel == null) {
			return null;
		}

		channel.setCategory(CATEGORY);
		channel.setBypassGroupIsolation(true);
		return new SessionChannel(channel, MusicEncoder.create(api, logger, bitrate));
	}

	/**
	 * Make the channel's targets exactly these connections.
	 *
	 * Diffed rather than cleared and refilled: the pump sends from another thread,
	 * and a clear-then-add would drop a frame for everyone on every refresh. A
	 * connection object that changed for the same player (they reconnected) is
	 * swapped.
	 */
	public synchronized void retarget(Map<UUID, VoicechatConnection> wanted) {
		targets.entrySet().removeIf(entry -> {
			VoicechatConnection next = wanted.get(entry.getKey());

			if (next != null && Objects.equals(next, entry.getValue())) {
				return false;
			}

			channel.removeTarget(entry.getValue());
			return true;
		});

		for (Map.Entry<UUID, VoicechatConnection> entry : wanted.entrySet()) {
			if (!targets.containsKey(entry.getKey())) {
				channel.addTarget(entry.getValue());
				targets.put(entry.getKey(), entry.getValue());
			}
		}
	}

	/** Encode and send one frame to every target. */
	public void send(short[] frame) {
		byte[] packet = encoder.encode(frame);

		if (packet.length > 0) {
			channel.send(packet);
		}
	}

	/** End the current stream on every client, so a pause or a track change does not smear. */
	public void flush() {
		channel.flush();
		encoder.resetState();
	}

	public synchronized void close() {
		channel.clearTargets();
		targets.clear();
		encoder.close();
	}
}
