package net.skybattlestats.core;

/** The five kill/death types shown in the menu and stored in the database. */
public enum KillCategory {
	MELEE("melee", "Melee"),
	RANGED("ranged", "Ranged"),
	EXPLOSIVE("explosive", "Explosive"),
	VOID("void", "Void"),
	OTHER("other", "Other");

	public final String id;
	public final String label;

	KillCategory(String id, String label) {
		this.id = id;
		this.label = label;
	}

	/** Sub-types that are grouped under {@link #OTHER}. */
	public static final String SPLEEF = "spleef";
	public static final String CLEANSING_ORB = "cleansing_orb";
	public static final String COMBAT_LOG = "combat_log";
	public static final String SUFFOCATION = "suffocation";
	public static final String FALL = "fall";
	public static final String MAGIC = "magic";
	public static final String LAVA = "lava";
	public static final String HOOK = "hook";
	/** A death only: you left a game you were still alive in (disconnect, quit, teleport away). */
	public static final String DISCONNECT = "disconnect";
	public static final String UNKNOWN = "unknown";

	/** The category for a stored id ("melee", …); unknown ids count as Other. */
	public static KillCategory byId(String id) {
		for (KillCategory c : values()) if (c.id.equals(id)) return c;
		return OTHER;
	}

	/** "Melee", "Ranged", … or for Other the detail ("Spleef", "Cleansing Orb", …). */
	public static String howLabel(String category, String detail) {
		KillCategory c = byId(category);
		return c == OTHER && detail != null ? detailLabel(detail) : c.label;
	}

	public static String detailLabel(String detail) {
		if (detail == null) return "";
		return switch (detail) {
			case SPLEEF -> "Spleef";
			case CLEANSING_ORB -> "Cleansing Orb";
			case COMBAT_LOG -> "Combat log";
			case SUFFOCATION -> "Suffocation";
			case FALL -> "Fall damage";
			case MAGIC -> "Magic";
			case LAVA -> "Lava";
			case HOOK -> "Hooked";
			case DISCONNECT -> "Disconnected";
			default -> "Unknown";
		};
	}

	/** Fixed order for showing the "Other" breakdown. */
	public static final String[] OTHER_DETAILS = {SPLEEF, CLEANSING_ORB, COMBAT_LOG, SUFFOCATION, FALL, MAGIC, LAVA, HOOK, UNKNOWN};
}
