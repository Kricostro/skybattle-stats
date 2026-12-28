package net.skybattlestats.core;

import java.util.Arrays;

/**
 * Timing for the menu's small animations: values that glide to their target, and short one-off effects.
 * Everything goes by the clock, so it looks the same at 30 and 300 fps. No Minecraft code, so it can be tested.
 */
public final class Anim {
	private final float[] values;
	private long lastFrame;
	private float step; // how much of the remaining distance is covered this frame (at the normal speed)

	public Anim(int slots) {
		values = new float[slots];
	}

	/** Call once per frame, before the other methods. */
	public void frame(long nowNanos) {
		// The first frame, or one after a hiccup, counts as a normal one: no jumps.
		float ms = lastFrame == 0 ? 16f : Math.min(50f, Math.max(0f, (nowNanos - lastFrame) / 1_000_000f));
		lastFrame = nowNanos;
		step = 1f - (float) Math.exp(-ms / 55f);
	}

	/** Moves this slot towards the target and returns where it is now. */
	public float glide(int slot, float target) {
		float v = values[slot];
		v += (target - v) * step;
		if (Math.abs(target - v) < 0.002f) v = target;
		return values[slot] = v;
	}

	public void reset(int from, int to) {
		Arrays.fill(values, from, to, 0f);
	}

	/** How far a one-off effect is: 0 = just started, 1 = over (also when it never started: startedAt 0). Slows down at the end. */
	public static float progress(long startedAtNanos, long nowNanos, int durationMs) {
		if (startedAtNanos == 0) return 1f;
		float t = (nowNanos - startedAtNanos) / (durationMs * 1_000_000f);
		if (t >= 1f) return 1f;
		if (t <= 0f) return 0f;
		float left = 1f - t;
		return 1f - left * left * left;
	}

	/** The colour (ARGB) between a (0) and b (1). */
	public static int mix(int a, int b, float amount) {
		float t = Math.max(0f, Math.min(1f, amount));
		int out = 0;
		for (int shift = 0; shift < 32; shift += 8) {
			int ca = (a >>> shift) & 0xFF, cb = (b >>> shift) & 0xFF;
			out |= Math.round(ca + (cb - ca) * t) << shift;
		}
		return out;
	}

	/** The same colour, more see-through: 1 = unchanged, 0 = invisible. */
	public static int fade(int argb, float amount) {
		float t = Math.max(0f, Math.min(1f, amount));
		return Math.round((argb >>> 24) * t) << 24 | (argb & 0xFFFFFF);
	}
}
