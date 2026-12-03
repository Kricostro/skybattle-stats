package net.skybattlestats;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.skybattlestats.core.GameRecord;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Your teammates in a running game, from the scoreboard teams (MCC Island doesn't list them in chat). Only used as
 * candidates: the backend asks MCC Island whether any of them is in a party with you, so a wrong guess costs
 * nothing but a lookup.
 */
final class Teammates {
	private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");
	private static Method colorMethod;
	private static boolean colorUnavailable;

	private Teammates() {
	}

	/**
	 * Players in the tab list who share your scoreboard team, or (if nobody does) whose team has your team's colour.
	 * Empty when it can't tell (no team, or so many players that it isn't a team).
	 */
	static List<String> find(Minecraft client) {
		List<String> sameTeam = new ArrayList<>();
		List<String> sameColour = new ArrayList<>();
		ClientPacketListener connection = client.getConnection();
		if (connection == null || client.level == null) return List.of();
		Scoreboard board = client.level.getScoreboard();
		String me = client.getUser().getName();
		PlayerTeam mine = board.getPlayersTeam(me);
		if (mine == null) return List.of();
		Object myColour = colour(mine);
		for (PlayerInfo p : connection.getOnlinePlayers()) {
			String n = p.getProfile() == null ? null : p.getProfile().name();
			if (n == null || n.equalsIgnoreCase(me) || !NAME.matcher(n).matches()) continue;
			PlayerTeam t = board.getPlayersTeam(n);
			if (t == null) continue;
			if (t == mine) sameTeam.add(n);
			else if (myColour != null && myColour == colour(t)) sameColour.add(n);
		}
		if (!sameTeam.isEmpty()) return sameTeam.size() <= GameRecord.MAX_TEAMMATES ? sameTeam : List.of();
		return sameColour.size() <= GameRecord.MAX_TEAMMATES ? sameColour : List.of();
	}

	/**
	 * The team's colour (red, blue, …), or null for no colour or a plain one (white/grey, used outside teams).
	 * Read by reflection so a renamed method in a future Minecraft only turns this fallback off.
	 */
	private static Object colour(PlayerTeam team) {
		if (colorUnavailable) return null;
		try {
			if (colorMethod == null) colorMethod = PlayerTeam.class.getMethod("getColor");
			Object c = colorMethod.invoke(team);
			if (c == null || c == ChatFormatting.RESET || c == ChatFormatting.WHITE || c == ChatFormatting.GRAY
					|| c == ChatFormatting.DARK_GRAY) return null;
			return c;
		} catch (Throwable t) {
			colorUnavailable = true;
			return null;
		}
	}
}
