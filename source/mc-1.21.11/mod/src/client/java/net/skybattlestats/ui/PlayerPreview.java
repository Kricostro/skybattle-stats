package net.skybattlestats.ui;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.component.ResolvableProfile;

import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * A 3D copy of a player (with their skin) for the stats menu, drawn like the player in the inventory:
 * it turns to follow the mouse, crouches while Shift is held and swings its arm on a left click.
 * It's a stand-alone entity that's never added to the world.
 */
final class PlayerPreview {
	private static final long SWING_MS = 300; // a normal arm swing (6 ticks)

	// Swing animation fields in LivingEntity, found by name. Minecraft 1.21.11 is obfuscated when it runs, so
	// these usually aren't found; the swing then comes from getAttackAnim() below alone.
	private static final Field SWINGING_ARM = field("swingingArm", InteractionHand.class);
	private static final Field ATTACK_ANIM = field("attackAnim", float.class);
	private static final Field O_ATTACK_ANIM = field("oAttackAnim", float.class);

	private final Model entity;

	private PlayerPreview(Model entity) {
		this.entity = entity;
	}

	/** Your own player, with your skin and skin layers. Null if not in a world. */
	static PlayerPreview ofLocalPlayer() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) return null;
		return new PlayerPreview(new Model(mc.player.getGameProfile(), true));
	}

	/** Another player, from a profile that includes their skin (see {@link #lookup}). Null if not in a world. */
	static PlayerPreview of(GameProfile profile) {
		if (Minecraft.getInstance().level == null || profile == null) return null;
		return new PlayerPreview(new Model(profile, false));
	}

	/** Finds a player's profile with skin through Minecraft's skin cache (by UUID if known, else by name). */
	static CompletableFuture<GameProfile> lookup(UUID uuid, String name) {
		ResolvableProfile profile = uuid != null ? ResolvableProfile.createUnresolved(uuid) : ResolvableProfile.createUnresolved(name);
		return Minecraft.getInstance().playerSkinRenderCache().lookup(profile)
				.thenApply(info -> info.map(PlayerSkinRenderCache.RenderInfo::gameProfile).orElse(null));
	}

	String name() {
		return entity.getGameProfile().name();
	}

	void setCrouching(boolean crouching) {
		if (entity.crouching == crouching) return;
		entity.crouching = crouching;
		entity.applyPose();
	}

	void swing() {
		entity.swingStart = System.currentTimeMillis();
		set(SWINGING_ARM, InteractionHand.MAIN_HAND);
	}

	/** Draws the model inside the box (x0, y0)-(x1, y1), looking towards the mouse. */
	void draw(GuiGraphics g, int x0, int y0, int x1, int y1, int size, int mouseX, int mouseY) {
		float swing = entity.swingProgress();
		setFloat(ATTACK_ANIM, swing);
		setFloat(O_ATTACK_ANIM, swing);
		InventoryScreen.renderEntityInInventoryFollowsMouse(g, x0, y0, x1, y1, size, 0.0625f, mouseX, mouseY, entity);
	}

	private void set(Field f, Object value) {
		if (f == null) return;
		try {
			f.set(entity, value);
		} catch (Throwable ignored) {
			// cosmetic only
		}
	}

	private void setFloat(Field f, float value) {
		if (f == null) return;
		try {
			f.setFloat(entity, value);
		} catch (Throwable ignored) {
			// cosmetic only
		}
	}

	private static Field field(String name, Class<?> type) {
		try {
			Field f = LivingEntity.class.getDeclaredField(name);
			if (f.getType() != type) return null;
			f.setAccessible(true);
			return f;
		} catch (Throwable t) {
			return null;
		}
	}

	/** The entity that gets drawn. Never ticked or added to the world. */
	static final class Model extends RemotePlayer {
		private final boolean self;
		private PlayerInfo info;
		boolean crouching;
		long swingStart;

		Model(GameProfile profile, boolean self) {
			super(Minecraft.getInstance().level, profile);
			this.self = self;
			this.setCustomNameVisible(false);
			this.setId(-1);
		}

		void applyPose() {
			try {
				this.setPose(crouching ? Pose.CROUCHING : Pose.STANDING);
			} catch (Throwable ignored) {
				// isCrouching() below still covers it
			}
		}

		float swingProgress() {
			if (swingStart <= 0) return 0;
			long t = System.currentTimeMillis() - swingStart;
			return t >= SWING_MS ? 0 : (float) t / SWING_MS;
		}

		@Override
		public PlayerSkin getSkin() {
			LocalPlayer me = Minecraft.getInstance().player;
			if (self && me != null) return me.getSkin();
			if (info == null) info = new PlayerInfo(this.getGameProfile(), false);
			return info.getSkin();
		}

		@Override
		public boolean isModelPartShown(PlayerModelPart part) {
			if (part == PlayerModelPart.CAPE) return false;
			LocalPlayer me = Minecraft.getInstance().player;
			return !self || me == null || me.isModelPartShown(part); // your own skin-layer settings
		}

		@Override
		public boolean isInvisibleTo(Player player) {
			return true; // no name tag above the model
		}

		// The next three aren't marked @Override on purpose: they exist in Minecraft today, and if a
		// future version renames them the mod still builds (the model just won't crouch / swing).

		public boolean isCrouching() {
			return crouching;
		}

		public boolean isShiftKeyDown() {
			return crouching;
		}

		public float getAttackAnim(float partialTick) {
			return swingProgress();
		}
	}
}
