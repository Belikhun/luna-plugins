package dev.belikhun.luna.music.mc.compat;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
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

	/** Yellow while the song is in kiai, purple otherwise; sent only when it changes. */
	public static void bossKiai(ServerBossEvent bar, boolean kiai) {
		BossEvent.BossBarColor colour = kiai ? BossEvent.BossBarColor.YELLOW : BossEvent.BossBarColor.PURPLE;

		if (bar.getColor() != colour) {
			bar.setColor(colour);
		}
	}

	/**
	 * Show particles to one player only: a packet, not a world event.
	 *
	 * @param spread how far from the point each particle may start, per axis
	 * @param count 0 makes the three spread values a direction or a colour instead, as the game defines per particle
	 */
	public static void particles(ServerPlayer viewer, ParticleOptions particle, double x, double y, double z, float spreadX, float spreadY, float spreadZ, float speed, int count) {
		viewer.connection.send(new ClientboundLevelParticlesPacket(particle, false, x, y, z, spreadX, spreadY, spreadZ, speed, count));
	}
}
