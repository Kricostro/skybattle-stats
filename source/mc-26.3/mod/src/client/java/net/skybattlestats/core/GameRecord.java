package net.skybattlestats.core;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** One Sky Battle game as the mod saw it. Uploaded to the backend when the game ends. */
public final class GameRecord {
	/** A death in the first 30 seconds of a game doesn't count (it's still kept for the game's details). */
	public static final long EARLY_DEATH_MS = 30_000;

	public record Kill(String victim, KillCategory category, String detail, String raw, long at) {
	}

	public record Death(String killer, KillCategory category, String detail, String raw, long at) {
	}

	public final UUID clientGameId = UUID.randomUUID();
	public final long startedAt;
	public long endedAt;
	/** When the player stopped playing (eliminated or survived). Spectating after that isn't play time. */
	public long playEndedAt;
	public final List<Kill> kills = new ArrayList<>();
	public Death death;
	public Integer assists;
	public Integer summaryEliminations;
	public Integer survivedSeconds;
	public Integer playersOutlived;
	public Integer teamsOutlived;
	public Integer placement;
	public Integer score;
	public String teamName;
	public Integer teamScore;
	public boolean survivedBattle;
	public boolean leftEarly;
	/** When the game itself ended (Game Over / a winner announced), or 0 if the player left before that. */
	public long gameOverAt;
	public boolean inParty;
	public final List<String> partyMembers = new ArrayList<>();
	/** You joined or made a party during this game, so being in a party when it ended says nothing about it. */
	public boolean partyJoinedDuringGame;
	/** The party the game started with was left or disbanded during the game (so MCC Island saying "no party" right after it is no surprise). */
	public boolean partyLeftDuringGame;
	/**
	 * Other players on your team, from the scoreboard (may be empty or not quite right). The backend asks MCC
	 * Island whether any of them is in a party with you; a party they share without you doesn't count.
	 */
	public final List<String> teammates = new ArrayList<>();
	public int assistEvents;
	/** Plobby (private lobby) evidence. The sidebar title is the reliable signal; chat is the fallback. */
	public Boolean sidebarSaysPlobby;
	public boolean chatSaysPlobby;
	/** Sky Battle Solo: not tracked at all. */
	public boolean otherMode;
	/** The intro banner or the sidebar title said "Mini". */
	public boolean miniByName;
	/** What the backend made of it, once uploaded (null = not yet). */
	public Boolean miniFromServer;
	/** Highest player total the sidebar showed during the game ("PLAYERS REMAINING: x/N"), 0 if never seen. */
	public int maxPlayersSeen;

	/** Most real players the tab list showed during the game, 0 if never read. Only used when chat can't tell. */
	public int maxPlayersInTab;
	/** The tracker's best guess when nothing else can tell (see GameTracker.guessKind). */
	Boolean miniGuess;

	// What chat says about the size of the game. Regular and Mini Sky Battle have the same intro banner, but chat
	// announces every death, every eliminated team and "20 players remain!", which gives the size away.
	private final Set<String> teamsSeen = new HashSet<>();
	private final Set<String> playersOut = new HashSet<>();
	/** Players at the start, from the first "N players remain!" plus the deaths before it. 0 = not announced yet. */
	private int playersAtStart;

	/** Regular Sky Battle starts with more than this many players (usually 32); Mini Sky Battle has 16. */
	public static final int MINI_MAX_PLAYERS = 16;
	/** Mini Sky Battle has 4 teams, regular Sky Battle 8. */
	public static final int MINI_TEAMS = 4;
	/** At most this many teammates are sent (Sky Battle teams are 4 players). */
	public static final int MAX_TEAMMATES = 7;

	public GameRecord(long startedAt) {
		this.startedAt = startedAt;
	}

	/** Anyone's death (from the kill feed). */
	public void sawDeath(String name) {
		if (name != null) playersOut.add(name.toLowerCase(Locale.ROOT));
	}

	/** A team that took part ("Lime Team was eliminated.", the final standings, your own team). */
	public void sawTeam(String team) {
		if (team != null) teamsSeen.add(team.toLowerCase(Locale.ROOT));
	}

	/** "N players remain!" */
	public void sawPlayersRemain(int remaining) {
		if (playersAtStart == 0) playersAtStart = remaining + playersOut.size();
	}

	/**
	 * What chat and the end-of-game summary say: TRUE = Mini Sky Battle, FALSE = regular, null = can't tell (the
	 * player left before anything was announced).
	 */
	private Boolean miniFromChat() {
		if (teamsSeen.size() > MINI_TEAMS || playersOut.size() > MINI_MAX_PLAYERS || playersAtStart > MINI_MAX_PLAYERS + 1
				|| (teamsOutlived != null && teamsOutlived >= MINI_TEAMS) || (placement != null && placement > MINI_TEAMS)
				|| (playersOutlived != null && playersOutlived >= MINI_MAX_PLAYERS)) return false;
		if (playersAtStart > 0) return true;
		// Your team's place plus the teams it outlived is the number of teams.
		if (placement != null && teamsOutlived != null) return true;
		return null;
	}

	/**
	 * Mini Sky Battle (16 players, 4 teams) or regular Sky Battle (about 32 players, 8 teams). Plobby games are
	 * always plobby games (a private lobby is often small anyway).
	 */
	public boolean mini() {
		if (plobby()) return false;
		if (miniFromServer != null) return miniFromServer;
		Boolean known = knownMini();
		if (known != null) return known;
		return miniGuess != null && miniGuess;
	}

	/** Mini (TRUE) or regular (FALSE) as the game itself showed it; null if it didn't. Plobbies aside. */
	Boolean knownMini() {
		if (miniByName) return true;
		if (maxPlayersSeen > 0) return maxPlayersSeen <= MINI_MAX_PLAYERS && teamsSeen.size() <= MINI_TEAMS;
		return miniFromChat();
	}

	/** How the kind of lobby was worked out, for the log. */
	public String sizeInfo() {
		return "players=" + (playersAtStart > 0 ? playersAtStart : "?") + " teams=" + teamsSeen.size()
				+ " sidebar=" + maxPlayersSeen + " tab=" + maxPlayersInTab;
	}

	/** Which stats this game counts in: public, plobby or mini. */
	public Lobby lobby() {
		return plobby() ? Lobby.PLOBBY : mini() ? Lobby.MINI : Lobby.PUBLIC;
	}

	/** Not tracked at all (Sky Battle Solo): not saved, not uploaded, not in any stats. */
	public boolean ignored() {
		return otherMode;
	}

	public void addPartyMember(String name) {
		if (name == null) return;
		for (String m : partyMembers) if (m.equalsIgnoreCase(name)) return;
		partyMembers.add(name);
	}

	public void addTeammate(String name) {
		if (name == null || teammates.size() >= MAX_TEAMMATES) return;
		for (String t : teammates) if (t.equalsIgnoreCase(name)) return;
		teammates.add(name);
	}

	public boolean hasKilled(String victim) {
		for (Kill k : kills) if (k.victim().equalsIgnoreCase(victim)) return true;
		return false;
	}

	/** True if this game was played in a plobby (counted separately from the normal queues). */
	public boolean plobby() {
		return sidebarSaysPlobby != null ? sidebarSaysPlobby : chatSaysPlobby;
	}

	/**
	 * Public games only: died or left in the first 30 seconds ({@link #EARLY_DEATH_MS}). Such a game is neither
	 * a death nor a game played (its kills and assists still count). Plobby games have no 30-second rules.
	 */
	public boolean earlyExit() {
		if (plobby()) return false;
		long cutoff = startedAt + EARLY_DEATH_MS;
		if (death != null) return death.at() < cutoff;
		return leftEarly && endedAt > 0 && endedAt < cutoff;
	}

	/** Whether this game adds a death to the stats. */
	public boolean deathCounts() {
		return death != null && !earlyExit();
	}

	/** Whether this game counts as a game played (and can count as a win). */
	public boolean countsAsGame() {
		return !earlyExit();
	}

	public boolean won() {
		return placement != null && placement == 1;
	}

	public int effectiveAssists() {
		return assists != null ? assists : assistEvents;
	}

	public long playMillis() {
		long end = playEndedAt > 0 ? playEndedAt : endedAt;
		return Math.max(0, end - startedAt);
	}

	public String toJson(String modVersion) {
		StringBuilder sb = new StringBuilder(512);
		sb.append('{');
		field(sb, "clientGameId", clientGameId.toString()).append(',');
		field(sb, "startedAt", Instant.ofEpochMilli(startedAt).toString()).append(',');
		field(sb, "endedAt", Instant.ofEpochMilli(endedAt).toString()).append(',');
		sb.append("\"kills\":[");
		for (int i = 0; i < kills.size(); i++) {
			Kill k = kills.get(i);
			if (i > 0) sb.append(',');
			sb.append('{');
			field(sb, "victim", k.victim()).append(',');
			field(sb, "category", k.category().id).append(',');
			field(sb, "detail", k.detail()).append(',');
			field(sb, "raw", k.raw()).append(',');
			field(sb, "at", Instant.ofEpochMilli(k.at()).toString());
			sb.append('}');
		}
		sb.append("],\"death\":");
		if (death == null) {
			sb.append("null");
		} else {
			sb.append('{');
			field(sb, "killer", death.killer()).append(',');
			field(sb, "category", death.category().id).append(',');
			field(sb, "detail", death.detail()).append(',');
			field(sb, "raw", death.raw()).append(',');
			field(sb, "at", Instant.ofEpochMilli(death.at()).toString());
			sb.append('}');
		}
		sb.append(',');
		num(sb, "assists", assists).append(',');
		num(sb, "summaryEliminations", summaryEliminations).append(',');
		num(sb, "survivedSeconds", survivedSeconds).append(',');
		num(sb, "playersOutlived", playersOutlived).append(',');
		num(sb, "teamsOutlived", teamsOutlived).append(',');
		num(sb, "placement", placement).append(',');
		num(sb, "score", score).append(',');
		field(sb, "teamName", teamName).append(',');
		num(sb, "teamScore", teamScore).append(',');
		sb.append("\"leftEarly\":").append(leftEarly).append(',');
		if (gameOverAt > 0) field(sb, "gameOverAt", Instant.ofEpochMilli(gameOverAt).toString()).append(',');
		boolean plobby = plobby(); // party doesn't matter in plobbies
		sb.append("\"inParty\":").append(inParty && !plobby).append(',');
		sb.append("\"plobby\":").append(plobby).append(',');
		sb.append("\"mini\":").append(mini()).append(',');
		sb.append("\"partyMembers\":");
		names(sb, plobby ? List.of() : partyMembers).append(',');
		sb.append("\"partyJoinedDuringGame\":").append(partyJoinedDuringGame && !plobby).append(',');
		sb.append("\"partyLeftDuringGame\":").append(partyLeftDuringGame && !plobby).append(',');
		sb.append("\"teammates\":");
		names(sb, plobby ? List.of() : teammates).append(',');
		field(sb, "modVersion", modVersion);
		sb.append('}');
		return sb.toString();
	}

	private static StringBuilder names(StringBuilder sb, List<String> list) {
		sb.append('[');
		for (int i = 0; i < list.size(); i++) {
			if (i > 0) sb.append(',');
			sb.append(quote(list.get(i)));
		}
		return sb.append(']');
	}

	private static StringBuilder field(StringBuilder sb, String name, String value) {
		return sb.append(quote(name)).append(':').append(value == null ? "null" : quote(value));
	}

	private static StringBuilder num(StringBuilder sb, String name, Integer value) {
		return sb.append(quote(name)).append(':').append(value == null ? "null" : value.toString());
	}

	static String quote(String s) {
		StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
					else sb.append(c);
				}
			}
		}
		return sb.append('"').toString();
	}
}
