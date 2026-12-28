package net.skybattlestats.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;

/**
 * Follows MCC Island chat to know when a Sky Battle game starts and ends, and records the player's
 * kills, death and end-of-game summary. Pure Java: the Minecraft side just feeds it chat text and events.
 */
public final class GameTracker {
	private static final long INTRO_VALID_MS = 5 * 60_000;       // banner -> "Game Started!" must be within this
	private static final long MAX_GAME_MS = 20 * 60_000;         // safety net if no end message ever arrives
	private static final long AFTER_TEAM_RESULT_MS = 3_000;      // let the team summary lines arrive
	private static final long AFTER_GAME_OVER_MS = 10_000;
	private static final long PLOBBY_HINT_VALID_MS = 15 * 60_000;  // a plobby chat message counts for this long
	private static final long SIDEBAR_FRESH_MS = 30_000;
	private static final long SAME_KIND_MS = 20 * 60_000; // a game this soon after another one is usually the same kind
	private static final int TAB_MIN_PLAYERS = 9;         // with fewer names the tab list isn't showing the whole game

	private enum SummaryBlock { NONE, PERSONAL, TEAM }

	private final SessionStats session;
	private final PartyState party;
	private final Consumer<GameRecord> onGameFinished;

	private String self = "";
	private long introAt = -1;
	private boolean introMini;
	/** Deaths between the intro banner and "Game Started!" (someone who left while waiting): part of the player count. */
	private final List<String> deathsBeforeStart = new ArrayList<>();
	private GameRecord current;
	private SummaryBlock block = SummaryBlock.NONE;
	private long finalizeAt = -1;
	private long plobbyHintAt = -1;
	private Boolean lastSidebarPlobby; // null = no Sky Battle sidebar seen recently
	private long lastSidebarAt = -1;
	private Boolean lastKnownMini;     // the last public game whose kind was certain
	private long lastKnownMiniAt;
	private boolean tabListProvedRight; // in the last such game, the tab list's player count agreed

	public GameTracker(SessionStats session, PartyState party, Consumer<GameRecord> onGameFinished) {
		this.session = session;
		this.party = party;
		this.onGameFinished = onGameFinished;
	}

	public void setSelf(String username) {
		this.self = username == null ? "" : username;
		party.setSelf(this.self);
	}

	public GameRecord current() {
		return current;
	}

	public boolean inGame() {
		return current != null;
	}

	/** Feed every system chat message (not action-bar text) while on MCC Island. */
	public void onMessage(String text, long now) {
		List<String> lines = ChatParser.lines(text);
		if (lines.isEmpty()) return;

		if (ChatParser.isSkyBattleIntro(lines)) {
			if (current != null) finish(now, End.LOST);
			introAt = now;
			introMini = ChatParser.isMiniIntro(lines);
			deathsBeforeStart.clear();
			return;
		}
		if (ChatParser.isOtherGameIntro(lines)) {
			if (current != null) finish(now, End.LOST);
			introAt = -1;
			return;
		}
		for (String line : lines) onLine(line, now);
	}

	/**
	 * Feed every message written by a player. Only "[Party] …" and "[Plobby] …" lines are used: they show that the
	 * player is in a party (or a private lobby) and who else is.
	 */
	public void onPlayerChat(String text, long now) {
		String line = ChatParser.channelLine(text);
		if (line != null) onLine(line, now);
	}

	private void onLine(String line, long now) {
		if (ChatParser.PLOBBY_LEFT.matcher(line).matches()) {
			plobbyHintAt = -1;
			return;
		}
		if (ChatParser.PLOBBY_HINT.matcher(line).matches()) {
			plobbyHintAt = now;
			if (current != null && current.sidebarSaysPlobby == null) current.chatSaysPlobby = true;
			if (line.toLowerCase(Locale.ROOT).contains("private lobby")) return; // join/leave notice, nothing else to read
		}
		boolean wasInParty = party.inParty();
		if (party.onLine(line, now)) {
			if (current != null && current.inParty && wasInParty && !party.inParty()) current.partyLeftDuringGame = true;
			if (current != null && party.inParty()) {
				if (party.formedAt() < current.startedAt) {
					// e.g. party chat after a restart: the party was already there when this game started
					current.inParty = true;
					for (String m : party.membersBefore(current.startedAt)) current.addPartyMember(m);
				} else {
					current.partyJoinedDuringGame = true; // a party made mid-game doesn't make this a party game
				}
			}
			return;
		}

		if (ChatParser.GAME_STARTED.matcher(line).matches()) {
			if (current != null) finish(now, End.LOST);
			if (introAt >= 0 && now - introAt <= INTRO_VALID_MS) start(now);
			return;
		}
		if (current == null) {
			if (introAt >= 0) {
				ChatParser.DeathLine early = ChatParser.parseDeath(line);
				if (early != null) deathsBeforeStart.add(early.victim());
			}
			return;
		}

		ChatParser.DeathLine d = ChatParser.parseDeath(line);
		if (d != null) {
			onDeathLine(d, now);
			return;
		}

		Matcher m;
		if ((m = ChatParser.PLAYERS_REMAIN.matcher(line)).matches()) {
			current.sawPlayersRemain(Integer.parseInt(m.group(1)));
			return;
		}
		if ((m = ChatParser.TEAM_OUT.matcher(line)).matches() || (m = ChatParser.TEAM_STANDING.matcher(line)).matches()) {
			current.sawTeam(m.group(1));
			return;
		}
		if ((m = ChatParser.PERSONAL_ELIMINATED.matcher(line)).matches() && isSelf(m.group(1))) {
			block = SummaryBlock.PERSONAL;
			current.score = ChatParser.parseInt(m.group(2));
			current.survivedBattle = false;
			// Eliminated but the kill-feed line wasn't recognised: still a death (Other).
			if (current.death == null) current.death = new GameRecord.Death(null, KillCategory.OTHER, KillCategory.UNKNOWN, line, now);
			if (current.playEndedAt == 0) current.playEndedAt = now;
			return;
		}
		if ((m = ChatParser.PERSONAL_SURVIVED.matcher(line)).matches() && isSelf(m.group(1))) {
			gameOver(now); // you only "survive the battle" when it's over
			block = SummaryBlock.PERSONAL;
			current.score = ChatParser.parseInt(m.group(2));
			current.survivedBattle = true;
			if (current.playEndedAt == 0) current.playEndedAt = now;
			return;
		}
		if ((m = ChatParser.TEAM_FINISHED.matcher(line)).matches()) {
			gameOver(now); // "you finished Nth" only comes at the end
			block = SummaryBlock.TEAM;
			current.teamName = m.group(1);
			current.sawTeam(m.group(1));
			current.placement = Integer.parseInt(m.group(2));
			current.teamScore = ChatParser.parseInt(m.group(3));
			scheduleFinish(now + AFTER_TEAM_RESULT_MS);
			return;
		}
		if ((m = ChatParser.TEAM_ELIMINATED.matcher(line)).matches()) {
			block = SummaryBlock.TEAM;
			current.teamName = m.group(1);
			current.sawTeam(m.group(1));
			current.teamScore = ChatParser.parseInt(m.group(2));
			scheduleFinish(now + AFTER_TEAM_RESULT_MS);
			return;
		}
		if ((m = ChatParser.SURVIVED_FOR.matcher(line)).matches()) {
			if (block == SummaryBlock.PERSONAL) current.survivedSeconds = ChatParser.survivedSeconds(m);
			return;
		}
		if ((m = ChatParser.OUTLIVED_PLAYERS.matcher(line)).matches()) {
			if (block == SummaryBlock.PERSONAL) current.playersOutlived = Integer.parseInt(m.group(1));
			return;
		}
		if ((m = ChatParser.ELIMINATED_COUNT.matcher(line)).matches()) {
			if (block == SummaryBlock.PERSONAL) current.summaryEliminations = Integer.parseInt(m.group(1));
			return;
		}
		if ((m = ChatParser.ASSISTS_COUNT.matcher(line)).matches()) {
			if (block == SummaryBlock.PERSONAL) current.assists = Integer.parseInt(m.group(1));
			return;
		}
		if ((m = ChatParser.OUTLIVED_TEAMS.matcher(line)).matches()) {
			if (block == SummaryBlock.TEAM) {
				current.teamsOutlived = Integer.parseInt(m.group(1));
				finish(now, End.NORMAL);
			}
			return;
		}
		if (ChatParser.ASSIST_EVENT.matcher(line).matches()) {
			current.assistEvents++;
			return;
		}
		if (ChatParser.GAME_OVER.matcher(line).matches()) {
			gameOver(now);
			scheduleFinish(now + AFTER_GAME_OVER_MS);
			return;
		}
		if (ChatParser.WINS_THE_GAME.matcher(line).matches()) {
			gameOver(now);
			scheduleFinish(now + AFTER_TEAM_RESULT_MS);
		}
	}

	private void onDeathLine(ChatParser.DeathLine d, long now) {
		current.sawDeath(d.victim());
		if (d.killer() != null && isSelf(d.killer()) && !isSelf(d.victim())) {
			if (current.hasKilled(d.victim())) return; // same message twice
			current.kills.add(new GameRecord.Kill(d.victim(), d.category(), d.detail(), d.raw(), now));
		} else if (isSelf(d.victim()) && current.death == null) {
			current.death = new GameRecord.Death(d.killer(), d.category(), d.detail(), d.raw(), now);
			if (current.playEndedAt == 0) current.playEndedAt = now; // dead: spectating isn't play time
		}
	}

	private void start(long now) {
		current = new GameRecord(now);
		current.miniByName = introMini;
		current.inParty = party.inParty();
		for (String m : party.members()) current.addPartyMember(m);
		for (String name : deathsBeforeStart) current.sawDeath(name);
		deathsBeforeStart.clear();
		if (lastSidebarPlobby != null && now - lastSidebarAt <= SIDEBAR_FRESH_MS) current.sidebarSaysPlobby = lastSidebarPlobby;
		current.chatSaysPlobby = plobbyHintAt >= 0 && now - plobbyHintAt <= PLOBBY_HINT_VALID_MS;
		block = SummaryBlock.NONE;
		finalizeAt = -1;
		introAt = -1;
	}

	/** The game itself is over (not just this player's part in it). */
	private void gameOver(long now) {
		if (current != null && current.gameOverAt == 0) current.gameOverAt = now;
	}

	private void scheduleFinish(long at) {
		if (finalizeAt < 0 || at < finalizeAt) finalizeAt = at;
	}

	/** Same as {@link #onSidebar} without the sidebar lines. */
	public void onSidebarTitle(String title, long now) {
		onSidebar(title, List.of(), now);
	}

	/**
	 * Call about once a second with the sidebar (scoreboard) title, e.g. "MCCI: SKY BATTLE (Plobby)", and its
	 * lines (top to bottom, may be empty when no game is running). Only Sky Battle sidebars are trusted; once a
	 * game has shown "(Plobby)" it stays a plobby game. A title with "Mini" or a "PLAYERS REMAINING: x/N" line (N is
	 * 16 or less in Mini) also tells Mini Sky Battle apart; chat does that too (see {@link GameRecord#mini()}).
	 */
	public void onSidebar(String title, List<String> lines, long now) {
		if (title == null) return;
		String t = ChatParser.plain(title).toLowerCase(Locale.ROOT);
		if (!t.contains("sky battle")) return;
		if (ChatParser.isOtherSkyBattleMode(t)) {
			if (current != null) current.otherMode = true; // Solo: dropped when the game ends
			lastSidebarPlobby = null;
			return;
		}
		if (current != null && ChatParser.isMiniTitle(t)) current.miniByName = true;
		if (current != null && lines != null) {
			for (String line : lines) {
				int total = ChatParser.sidebarPlayerTotal(line);
				if (total > current.maxPlayersSeen) current.maxPlayersSeen = total;
			}
		}
		boolean plobby = t.contains("plobby") || t.contains("private");
		lastSidebarPlobby = plobby;
		lastSidebarAt = now;
		if (current != null) {
			if (plobby) current.sidebarSaysPlobby = true;
			else if (current.sidebarSaysPlobby == null) current.sidebarSaysPlobby = false;
		}
	}

	/**
	 * Teammates seen on the scoreboard right now (other players, not you). Sampled every few seconds while a game
	 * runs; only used while you're still alive in it (spectators may be moved to other teams). A sample with more
	 * than {@link GameRecord#MAX_TEAMMATES} names isn't a team and is ignored.
	 */
	public void onTeammates(List<String> names, long now) {
		if (current == null || names == null || names.isEmpty() || names.size() > GameRecord.MAX_TEAMMATES) return;
		if (current.death != null || current.playEndedAt != 0 || now - current.startedAt > MAX_GAME_MS) return;
		for (String n : names) if (n != null && !isSelf(n)) current.addTeammate(n);
	}

	/**
	 * How many players the tab list shows right now, sampled every few seconds while a game runs. Tells Mini from
	 * regular Sky Battle for players who leave before chat gives the size of the game away.
	 */
	public void onPlayersInTab(int count, long now) {
		if (current != null && count > current.maxPlayersInTab) current.maxPlayersInTab = count;
	}

	/** Call every client tick. */
	public void tick(long now) {
		if (current == null) return;
		if (finalizeAt >= 0 && now >= finalizeAt) finish(now, End.NORMAL);
		else if (now - current.startedAt > MAX_GAME_MS) finish(now, End.LOST);
	}

	/** The player switched world/server. If a game was running, they left it. */
	public void onWorldChanged(long now) {
		if (current != null) finish(now, End.LEFT);
	}

	/** Disconnected from MCC Island. */
	public void onDisconnect(long now) {
		if (current != null) finish(now, End.LEFT);
		introAt = -1;
	}

	/** Why a game record is being closed. */
	private enum End {
		/** The game's end messages arrived. */
		NORMAL,
		/** The player left: disconnected, quit, or was moved to another server/world. */
		LEFT,
		/** The mod lost track (a new game started first, or it ran far too long). */
		LOST
	}

	private void finish(long now, End end) {
		GameRecord g = current;
		boolean endMessagesSeen = finalizeAt >= 0;
		current = null;
		block = SummaryBlock.NONE;
		finalizeAt = -1;
		if (g == null) return;
		if (g.ignored()) return; // Sky Battle Solo isn't tracked (Mini is, separately)
		g.endedAt = now;
		boolean stillPlaying = g.playEndedAt == 0;
		g.leftEarly = end != End.NORMAL && stillPlaying;
		// Leaving a game you're still alive in counts as a death. This record is closed right after, so
		// leaving (or disconnecting) again can't add another one. Public games: not in the first 30 seconds
		// (then the game doesn't count at all, see GameRecord.earlyExit). Plobbies: always.
		if (end == End.LEFT && stillPlaying && g.death == null && g.gameOverAt == 0 && !endMessagesSeen
				&& (g.plobby() || now - g.startedAt >= GameRecord.EARLY_DEATH_MS)) {
			g.death = new GameRecord.Death(null, KillCategory.OTHER, KillCategory.DISCONNECT, "Disconnected", now);
			g.playEndedAt = now;
			if (g.survivedSeconds == null) g.survivedSeconds = (int) ((now - g.startedAt) / 1000);
		}
		if (g.placement == null && g.survivedBattle) g.placement = 1;
		if (!g.plobby()) guessKind(g, now);
		session.onGameFinished(g);
		onGameFinished.accept(g);
	}

	/**
	 * Mini or regular Sky Battle, for a player who left before the game showed it: by the tab list's player count
	 * (only if that was right in the last certain game), otherwise the same kind as the game just before.
	 */
	private void guessKind(GameRecord g, long now) {
		Boolean known = g.knownMini();
		if (known != null) {
			if (g.maxPlayersInTab > 0) tabListProvedRight = known == (g.maxPlayersInTab <= GameRecord.MINI_MAX_PLAYERS);
			lastKnownMini = known;
			lastKnownMiniAt = now;
		} else if (tabListProvedRight && g.maxPlayersInTab >= TAB_MIN_PLAYERS) {
			g.miniGuess = g.maxPlayersInTab <= GameRecord.MINI_MAX_PLAYERS;
		} else if (lastKnownMini != null && now - lastKnownMiniAt < SAME_KIND_MS) {
			g.miniGuess = lastKnownMini;
		}
	}

	private boolean isSelf(String name) {
		return !self.isEmpty() && self.equalsIgnoreCase(name);
	}
}
