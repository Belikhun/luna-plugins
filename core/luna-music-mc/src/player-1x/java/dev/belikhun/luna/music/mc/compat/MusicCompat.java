package dev.belikhun.luna.music.mc.compat;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.world.BossEvent;

/**
 * The game calls whose shape moved between lines, for 1.20 and 1.21. The 26.x
 * line adds an id to the boss event's constructor and gets its own copy of this
 * class under the same name, as luna-auth's compat does.
 */
public final class MusicCompat {
	private MusicCompat() {
	}

	public static ServerBossEvent bossEvent(Component name) {
		return new ServerBossEvent(name, BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS);
	}
}
