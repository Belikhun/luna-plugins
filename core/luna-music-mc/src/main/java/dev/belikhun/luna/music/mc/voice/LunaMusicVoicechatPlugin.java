package dev.belikhun.luna.music.mc.voice;

import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.VolumeCategory;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.LeaveGroupEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerStateChangedEvent;
import de.maxhenkel.voicechat.api.events.RemoveGroupEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import dev.belikhun.luna.music.api.MusicEngine;
import dev.belikhun.luna.music.api.voice.SessionChannel;

/**
 * Luna Music's registration with Simple Voice Chat: the volume category every
 * listener gets a slider for, and the events that change who hears what.
 *
 * Group joins and leaves are what move a listener between the radio and their
 * group's own player; connection changes are what make a player start or stop
 * hearing at all. The engine recomputes on its own every second, so these only
 * make the change immediate.
 */
@ForgeVoicechatPlugin
public final class LunaMusicVoicechatPlugin implements VoicechatPlugin {
	@Override
	public String getPluginId() {
		return SessionChannel.CATEGORY;
	}

	@Override
	public void initialize(VoicechatApi api) {
		// the server API only exists once the voice server has started
	}

	@Override
	public void registerEvents(EventRegistration registration) {
		registration.registerEvent(VoicechatServerStartedEvent.class, event -> {
			VoicechatServerApi api = event.getVoicechat();
			registerCategory(api);
			MusicVoiceBridge.voiceStarted(api);
		});
		registration.registerEvent(VoicechatServerStoppedEvent.class, event -> MusicVoiceBridge.voiceStopped());
		registration.registerEvent(JoinGroupEvent.class, event -> changed());
		registration.registerEvent(LeaveGroupEvent.class, event -> changed());
		registration.registerEvent(RemoveGroupEvent.class, event -> {
			MusicEngine engine = MusicVoiceBridge.engine();

			if (engine != null && event.getGroup() != null) {
				engine.groupRemoved(event.getGroup().getId());
			}
		});
		registration.registerEvent(PlayerConnectedEvent.class, event -> changed());
		registration.registerEvent(PlayerDisconnectedEvent.class, event -> changed());
		registration.registerEvent(PlayerStateChangedEvent.class, event -> changed());
	}

	/**
	 * Join a voice server that is already running, for a mod loaded into a live
	 * game (see the forge bootstrap's LunaMusicLive). Voice chat only discovers
	 * plugins at boot, so no events reach this one: the engine's own once-a-second
	 * recompute stands in for the group and connection events.
	 */
	public static void attachLive(VoicechatServerApi api) {
		registerCategory(api);
		MusicVoiceBridge.voiceStarted(api);
	}

	private static void changed() {
		MusicEngine engine = MusicVoiceBridge.engine();

		if (engine != null) {
			engine.voiceChanged();
		}
	}

	private static void registerCategory(VoicechatServerApi api) {
		try {
			VolumeCategory category = api.volumeCategoryBuilder()
				.setId(SessionChannel.CATEGORY)
				.setName("Luna Music")
				.setDescription("Nhạc do người chơi yêu cầu")
				.setIcon(icon())
				.build();
			api.registerVolumeCategory(category);
		} catch (Throwable ignored) {
			// no slider; music still plays at the voice volume
		}
	}

	/** A 16x16 eighth note, drawn in code because the API wants an ARGB matrix. */
	private static int[][] icon() {
		int[][] pixels = new int[16][16];
		int note = 0xFFC084FC;

		// stem
		for (int y = 2; y <= 11; y++) {
			pixels[y][9] = note;
			pixels[y][10] = note;
		}

		// flag
		pixels[2][11] = note;
		pixels[3][11] = note;
		pixels[3][12] = note;
		pixels[4][12] = note;
		pixels[4][13] = note;
		pixels[5][13] = note;
		pixels[6][13] = note;
		pixels[7][12] = note;

		// head
		for (int y = 10; y <= 13; y++) {
			for (int x = 4; x <= 9; x++) {
				boolean corner = (y == 10 || y == 13) && (x == 4 || x == 9);

				if (!corner) {
					pixels[y][x] = note;
				}
			}
		}

		return pixels;
	}
}
