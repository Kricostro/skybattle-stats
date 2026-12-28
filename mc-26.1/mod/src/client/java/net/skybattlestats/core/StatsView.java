package net.skybattlestats.core;

import java.util.List;
import java.util.Map;

/**
 * One set of numbers shown in the menu (this session, daily, monthly or lifetime; public or plobby).
 * A null field means "not available for this view" and is shown as "—" or left out.
 */
public final class StatsView {
	/** One of your kills: who, and how (category id like "melee", detail like "spleef" for Other). */
	public record KillInfo(String victim, String category, String detail) {
	}

	/** How you died; killer is null for e.g. falling into the void on your own. */
	public record DeathInfo(String killer, String category, String detail) {
	}

	/**
	 * A game in "Last games". Clicking it shows the details: kills, death, team placement, time lived,
	 * game length (null if you left before the game ended) and assists.
	 */
	public record RecentGame(long startedAt, int kills, Integer placement, boolean won, boolean inParty, boolean died,
			boolean leftEarly, Integer assists, Integer survivedSeconds, Integer gameSeconds, Integer teamsOutlived,
			List<KillInfo> killList, DeathInfo death) {
	}

	public Integer games, wins, kills, deaths, assists, bestGame, partyKills, avgSurvivedSeconds;
	public Integer melee, ranged, explosive, voidKills, other;
	public Map<String, Integer> otherDetails;
	/** MCC Island's lifetime numbers: there's no void count, and Other = kills - melee - ranged - explosive. */
	public boolean official;
	public Long playMillis;
	public List<RecentGame> recent;

	public Integer typeCount(KillCategory c) {
		return switch (c) {
			case MELEE -> melee;
			case RANGED -> ranged;
			case EXPLOSIVE -> explosive;
			case VOID -> voidKills;
			case OTHER -> other;
		};
	}

	public Double kdr() {
		if (kills == null || deaths == null) return null;
		return deaths == 0 ? kills.doubleValue() : (double) kills / deaths;
	}

	public Double killsPerGame() {
		if (kills == null || games == null) return null;
		return games == 0 ? 0.0 : (double) kills / games;
	}

	public Double winRate() {
		if (wins == null || games == null || games == 0) return null;
		return (double) wins / games;
	}
}
