package net.skybattlestats.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** This session's games (since the game was launched). Lives only in memory. */
public final class SessionStats {
	private long islandMillis;
	private long islandJoinedAt = -1;
	private final List<GameRecord> games = new ArrayList<>();

	// ---- MCC Island connection time

	public synchronized void onIslandJoin(long now) {
		if (islandJoinedAt < 0) islandJoinedAt = now;
	}

	public synchronized void onIslandLeave(long now) {
		if (islandJoinedAt >= 0) {
			islandMillis += Math.max(0, now - islandJoinedAt);
			islandJoinedAt = -1;
		}
	}

	public synchronized long islandMillis(long now) {
		return islandMillis + (islandJoinedAt >= 0 ? Math.max(0, now - islandJoinedAt) : 0);
	}

	/**
	 * How the backend stored this game's party after asking MCC Island: it may have found a party that chat didn't
	 * show, or none where the mod still thought there was one.
	 */
	public synchronized void serverSaysParty(String clientGameId, boolean inParty, List<String> members) {
		for (GameRecord g : games) {
			if (g.plobby() || !g.clientGameId.toString().equals(clientGameId)) continue;
			g.inParty = inParty;
			if (!inParty) g.partyMembers.clear();
			for (String m : members) g.addPartyMember(m);
		}
	}

	/** The backend stored this game as Mini (or regular) Sky Battle: this session's numbers follow it. */
	public synchronized void serverSaysMini(String clientGameId, boolean mini) {
		for (GameRecord g : games) if (g.clientGameId.toString().equals(clientGameId)) g.miniFromServer = mini;
	}

	public synchronized void onGameFinished(GameRecord game) {
		games.add(game);
	}

	/**
	 * Numbers for public games (solo + party queue) or plobby games. The game in progress is included live,
	 * so kills show up in the menu right away.
	 */
	public synchronized StatsView view(boolean plobby, GameRecord current, long now) {
		return view(plobby ? Lobby.PLOBBY : Lobby.PUBLIC, current, now);
	}

	/** Numbers for one kind of lobby (public, plobby or mini). The game in progress is included live. */
	public synchronized StatsView view(Lobby lobby, GameRecord current, long now) {
		List<GameRecord> list = new ArrayList<>();
		for (GameRecord g : games) if (g.lobby() == lobby) list.add(g);
		boolean live = current != null && !current.ignored() && current.lobby() == lobby;

		StatsView v = new StatsView();
		int gamesN = 0, wins = 0, kills = 0, deaths = 0, assists = 0, best = 0, partyKills = 0;
		int melee = 0, ranged = 0, explosive = 0, voidK = 0, other = 0;
		long play = 0, survivedTotal = 0;
		int survivedSamples = 0;
		Map<String, Integer> details = new LinkedHashMap<>();
		List<GameRecord> all = new ArrayList<>(list);
		if (live) all.add(current);
		for (GameRecord g : all) {
			boolean finished = g != current;
			if (finished) {
				boolean counts = g.countsAsGame();
				if (counts) gamesN++;
				if (counts && g.won()) wins++;
				assists += g.effectiveAssists();
				best = Math.max(best, g.kills.size());
				if (counts && g.survivedSeconds != null) {
					survivedTotal += g.survivedSeconds;
					survivedSamples++;
				}
				play += g.playMillis();
			} else {
				long end = g.playEndedAt > 0 ? g.playEndedAt : now;
				play += Math.max(0, end - g.startedAt);
			}
			kills += g.kills.size();
			if (g.inParty) partyKills += g.kills.size();
			if (g.deathCounts()) deaths++;
			for (GameRecord.Kill k : g.kills) {
				switch (k.category()) {
					case MELEE -> melee++;
					case RANGED -> ranged++;
					case EXPLOSIVE -> explosive++;
					case VOID -> voidK++;
					case OTHER -> {
						other++;
						details.merge(k.detail() == null ? KillCategory.UNKNOWN : k.detail(), 1, Integer::sum);
					}
				}
			}
		}
		v.games = gamesN;
		v.wins = wins;
		v.kills = kills;
		v.deaths = deaths;
		v.assists = assists;
		v.bestGame = best;
		v.partyKills = partyKills;
		v.melee = melee;
		v.ranged = ranged;
		v.explosive = explosive;
		v.voidKills = voidK;
		v.other = other;
		v.otherDetails = details;
		v.playMillis = play;
		v.avgSurvivedSeconds = survivedSamples == 0 ? null : (int) (survivedTotal / survivedSamples);
		List<StatsView.RecentGame> recent = new ArrayList<>();
		for (int i = list.size() - 1; i >= 0 && recent.size() < 8; i--) {
			GameRecord g = list.get(i);
			List<StatsView.KillInfo> killList = new ArrayList<>();
			for (GameRecord.Kill k : g.kills) killList.add(new StatsView.KillInfo(k.victim(), k.category().id, k.detail()));
			StatsView.DeathInfo death = g.death == null ? null
					: new StatsView.DeathInfo(g.death.killer(), g.death.category().id, g.death.detail());
			Integer lived = g.survivedSeconds != null ? g.survivedSeconds
					: g.death != null ? (int) ((g.death.at() - g.startedAt) / 1000) : null;
			Integer gameSeconds = g.gameOverAt > 0 ? (int) ((g.gameOverAt - g.startedAt) / 1000) : null;
			recent.add(new StatsView.RecentGame(g.startedAt, g.kills.size(), g.placement, g.won(), g.inParty && !g.plobby(),
					g.death != null, g.leftEarly, g.effectiveAssists(), lived, gameSeconds, g.teamsOutlived, killList, death));
		}
		v.recent = recent;
		return v;
	}
}
