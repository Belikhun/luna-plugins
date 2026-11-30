package dev.belikhun.luna.music.mc.compat;

import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

/**
 * One floating text that exists for a single player.
 *
 * The text display is a real entity object that is never added to the world:
 * it only lends its id and its synced data, and the packets built from it go
 * to one connection. Nobody else sees it, nothing ticks it, and nothing is
 * saved.
 *
 * Its state is set through the entity's own save format rather than its
 * setters, which are private: the format is the one commands use, so it is
 * the stable way to say "see through blocks, full brightness, this
 * transformation, interpolate over N ticks". Setting {@code start_interpolation}
 * is always sent, even unchanged, because the game marks it dirty by force;
 * that is what makes every {@link #animate} begin a fresh interpolation from
 * wherever the client has got to.
 *
 * This is the 1.20-1.21 form. Later lines changed the spawn packet and the text
 * format, and supply their own class under this name.
 */
public final class LyricDisplay {
	/**
	 * Where a display is at one moment, relative to its fixed anchor.
	 *
	 * @param x east of the anchor, in blocks: the offset is in the world's axes, not the text's
	 * @param y above the anchor
	 * @param z south of the anchor
	 * @param yawDegrees turn about the text's own vertical axis, away from its fixed facing: a slight 3D lean
	 * @param rollDegrees tilt in the text's own plane
	 * @param opacity 4 (invisible) to 255; the client treats 0-3 as fully opaque, so 4 is the floor
	 * @param behind how far to sit behind and below-right of that place in the text's own frame,
	 *               as a multiple of the glow's offset: 0 for the text, 1 for its glow copy
	 */
	public record Frame(Component text, float x, float y, float z, float yawDegrees, float rollDegrees, float scale, int opacity, float behind) {
	}

	private final ServerPlayer viewer;
	private final Display.TextDisplay entity;
	private final double anchorX;
	private final double anchorY;
	private final double anchorZ;
	private final int lineWidth;
	private final float facingYaw;
	private final float facingPitch;

	private LyricDisplay(ServerPlayer viewer, Display.TextDisplay entity, double x, double y, double z, float facingYaw, float facingPitch, int lineWidth) {
		this.viewer = viewer;
		this.entity = entity;
		this.anchorX = x;
		this.anchorY = y;
		this.anchorZ = z;
		this.facingYaw = facingYaw;
		this.facingPitch = facingPitch;
		this.lineWidth = lineWidth;
	}

	/**
	 * Show a text to one player at a point in their world.
	 *
	 * The text does not turn to follow the camera: it keeps the facing it is
	 * given here, like a sign hung in the air, so walking round it shows it
	 * from the side. Where it hangs can still be moved, through its frames. A text display reads from the side its entity looks
	 * towards, so the facing is the direction from the text to its reader.
	 *
	 * @param facingYaw the game's yaw, in degrees, the text looks along
	 * @param facingPitch the game's pitch, positive looking down
	 * @param lineWidth pixels before the text wraps
	 */
	public static LyricDisplay spawn(ServerPlayer viewer, double x, double y, double z, float facingYaw, float facingPitch, int lineWidth, Frame first) {
		Display.TextDisplay entity = new Display.TextDisplay(EntityType.TEXT_DISPLAY, viewer.serverLevel());
		LyricDisplay display = new LyricDisplay(viewer, entity, x, y, z, facingYaw, facingPitch, lineWidth);
		entity.load(display.tag(first, 0));

		viewer.connection.send(new ClientboundAddEntityPacket(entity));

		List<SynchedEntityData.DataValue<?>> all = entity.getEntityData().getNonDefaultValues();

		if (all != null) {
			viewer.connection.send(new ClientboundSetEntityDataPacket(entity.getId(), all));
		}

		// everything is on its way; what changes from here is sent as a difference
		entity.getEntityData().packDirty();
		return display;
	}

	/** Move to a frame over a number of ticks, starting from wherever the client is now. */
	public void animate(Frame target, int ticks) {
		entity.load(tag(target, Math.max(1, ticks)));

		List<SynchedEntityData.DataValue<?>> changed = entity.getEntityData().packDirty();

		if (changed != null && !changed.isEmpty()) {
			viewer.connection.send(new ClientboundSetEntityDataPacket(entity.getId(), changed));
		}
	}

	public void remove() {
		viewer.connection.send(new ClientboundRemoveEntitiesPacket(entity.getId()));
	}

	public ServerPlayer viewer() {
		return viewer;
	}

	private CompoundTag tag(Frame frame, int ticks) {
		CompoundTag tag = new CompoundTag();

		// load() reads the position too, and a missing one reads as the origin
		ListTag position = new ListTag();
		position.add(DoubleTag.valueOf(anchorX));
		position.add(DoubleTag.valueOf(anchorY));
		position.add(DoubleTag.valueOf(anchorZ));
		tag.put("Pos", position);

		// the entity itself is left unrotated and the facing goes into the
		// transformation below: the game applies an entity's rotation before its
		// translation, which would tilt every offset with the text. Unrotated,
		// "down" is the world's down and a line can be steered in world space.
		ListTag facing = new ListTag();
		facing.add(FloatTag.valueOf(0f));
		facing.add(FloatTag.valueOf(0f));
		tag.put("Rotation", facing);

		tag.putString("billboard", "fixed");
		tag.putString("alignment", "center");
		tag.putBoolean("see_through", true);
		tag.putBoolean("shadow", true);
		tag.putInt("background", 0);
		tag.putInt("line_width", lineWidth);
		// a line that travels with a fast player ends up far from its anchor, and
		// the range is measured from the anchor
		tag.putFloat("view_range", 4.0f);

		CompoundTag brightness = new CompoundTag();
		brightness.putInt("sky", 15);
		brightness.putInt("block", 15);
		tag.put("brightness", brightness);

		tag.putString("text", Component.Serializer.toJson(frame.text()));
		tag.put("text_opacity", ByteTag.valueOf((byte) Math.max(4, Math.min(255, frame.opacity()))));

		// the first rotation is exactly what the game derives from an entity's
		// yaw and pitch for a fixed display (Display#orientation)
		Quaternionf rotation = new Quaternionf()
			.rotationYXZ((float) -Math.toRadians(facingYaw), (float) Math.toRadians(facingPitch), 0f)
			.rotateY((float) Math.toRadians(frame.yawDegrees()))
			.rotateZ((float) Math.toRadians(frame.rollDegrees()));

		Vector3f nudge = rotation.transform(new Vector3f(
			0.035f * frame.scale() * frame.behind(),
			-0.035f * frame.scale() * frame.behind(),
			-0.02f * frame.behind()
		));

		CompoundTag transformation = new CompoundTag();
		transformation.put("translation", floats(frame.x() + nudge.x, frame.y() + nudge.y, frame.z() + nudge.z));
		transformation.put("left_rotation", floats(rotation.x, rotation.y, rotation.z, rotation.w));
		transformation.put("scale", floats(frame.scale(), frame.scale(), frame.scale()));
		transformation.put("right_rotation", floats(0f, 0f, 0f, 1f));
		tag.put("transformation", transformation);

		tag.putInt("interpolation_duration", ticks);
		tag.putInt("start_interpolation", 0);
		return tag;
	}

	private static ListTag floats(float... values) {
		ListTag list = new ListTag();

		for (float value : values) {
			list.add(FloatTag.valueOf(value));
		}

		return list;
	}
}
