package net.skybattlestats.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.skybattlestats.core.StatsView;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Daily / monthly / lifetime numbers from the backend, for the public queues, plobbies and Mini Sky Battle. */
public final class RemoteStats {
	public StatsView dailyPublic, dailyPlobby, dailyMini, monthlyPublic, monthlyPlobby, monthlyMini;
	/** Straight from MCC Island's API (null if the player has the Statistics API setting off). */
	public StatsView lifetimePublic;
	/** MCC Island doesn't track plobbies, so lifetime plobby stats are the games the mod uploaded. */
	public StatsView lifetimePlobby;
	/**
	 * Mini Sky Battle: MCC Island's own Mini counters when the server sends them, otherwise the games the mod
	 * uploaded (a server that doesn't know about Mini yet sends neither: null).
	 */
	public StatsView lifetimeMini;
	public Boolean statsApiEnabled;

	static RemoteStats parse(String json) {
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		RemoteStats r = new RemoteStats();
		JsonObject daily = root.get("daily").getAsJsonObject();
		JsonObject monthly = root.get("monthly").getAsJsonObject();
		JsonObject lifetime = root.get("lifetime").getAsJsonObject();
		r.dailyPublic = tracked(daily.get("public"));
		r.dailyPlobby = tracked(daily.get("plobby"));
		r.monthlyPublic = tracked(monthly.get("public"));
		r.monthlyPlobby = tracked(monthly.get("plobby"));
		r.dailyMini = tracked(daily.get("mini"));
		r.monthlyMini = tracked(monthly.get("mini"));
		r.lifetimePlobby = tracked(lifetime.get("tracked").getAsJsonObject().get("plobby"));
		r.lifetimePublic = official(lifetime.get("official"));
		r.lifetimeMini = lifetime.has("officialMini") ? official(lifetime.get("officialMini"))
				: tracked(lifetime.get("tracked").getAsJsonObject().get("mini"));
		JsonElement enabled = lifetime.get("statsApiEnabled");
		r.statsApiEnabled = enabled == null || enabled.isJsonNull() ? null : enabled.getAsBoolean();
		return r;
	}

	/** Games uploaded by the mod: everything is known, including void / other kills. */
	private static StatsView tracked(JsonElement e) {
		if (e == null || e.isJsonNull()) return null;
		JsonObject o = e.getAsJsonObject();
		StatsView v = new StatsView();
		v.games = num(o, "games");
		v.wins = num(o, "wins");
		v.kills = num(o, "kills");
		v.deaths = num(o, "deaths");
		v.assists = num(o, "assists");
		v.bestGame = num(o, "bestGame");
		v.partyKills = num(o, "partyKills");
		v.avgSurvivedSeconds = num(o, "avgSurvived");
		Integer play = num(o, "playSeconds");
		v.playMillis = play == null ? null : play * 1000L;
		v.melee = num(o, "melee");
		v.ranged = num(o, "ranged");
		v.explosive = num(o, "explosive");
		v.voidKills = num(o, "void");
		v.other = num(o, "other");
		Map<String, Integer> details = new LinkedHashMap<>();
		JsonElement d = o.get("otherDetails");
		if (d != null && d.isJsonObject()) {
			for (Map.Entry<String, JsonElement> en : d.getAsJsonObject().entrySet()) details.put(en.getKey(), en.getValue().getAsInt());
		}
		v.otherDetails = details;
		List<StatsView.RecentGame> recent = new ArrayList<>();
		JsonElement rec = o.get("recent");
		if (rec != null && rec.isJsonArray()) {
			JsonArray arr = rec.getAsJsonArray();
			for (JsonElement el : arr) {
				JsonObject g = el.getAsJsonObject();
				long started = OffsetDateTime.parse(g.get("startedAt").getAsString()).toInstant().toEpochMilli();
				List<StatsView.KillInfo> killList = new ArrayList<>();
				JsonElement kl = g.get("killList");
				if (kl != null && kl.isJsonArray()) {
					for (JsonElement ke : kl.getAsJsonArray()) {
						JsonObject k = ke.getAsJsonObject();
						killList.add(new StatsView.KillInfo(str(k, "victim"), str(k, "category"), str(k, "detail")));
					}
				}
				JsonElement de = g.get("death");
				StatsView.DeathInfo death = null;
				if (de != null && de.isJsonObject()) {
					JsonObject dj = de.getAsJsonObject();
					death = new StatsView.DeathInfo(str(dj, "killer"), str(dj, "category"), str(dj, "detail"));
				}
				recent.add(new StatsView.RecentGame(started, g.get("kills").getAsInt(), num(g, "placement"),
						bool(g, "won"), bool(g, "inParty"), bool(g, "died"), bool(g, "leftEarly"), num(g, "assists"),
						num(g, "survivedSeconds"), num(g, "gameSeconds"), num(g, "teamsOutlived"), killList, death));
			}
		}
		v.recent = recent;
		return v;
	}

	/** Result of /skb &lt;player&gt;. {@code uuid} is null if MCC Island doesn't know the player. */
	public record Lookup(boolean found, String username, java.util.UUID uuid, boolean statsApiEnabled, StatsView lifetime) {
	}

	static Lookup parseLookup(String json) {
		JsonObject o = JsonParser.parseString(json).getAsJsonObject();
		boolean found = o.has("found") && o.get("found").getAsBoolean();
		String name = o.has("username") ? o.get("username").getAsString() : "";
		boolean enabled = o.has("statsApiEnabled") && !o.get("statsApiEnabled").isJsonNull() && o.get("statsApiEnabled").getAsBoolean();
		java.util.UUID uuid = o.has("uuid") && !o.get("uuid").isJsonNull() ? parseUuid(o.get("uuid").getAsString()) : null;
		return new Lookup(found, name, uuid, enabled, found ? official(o.get("lifetime")) : null);
	}

	/** Accepts UUIDs with or without dashes. */
	static java.util.UUID parseUuid(String s) {
		String hex = s.replace("-", "");
		if (!hex.matches("[0-9a-fA-F]{32}")) return null;
		return java.util.UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-"
				+ hex.substring(16, 20) + "-" + hex.substring(20));
	}

	/**
	 * MCC Island's own lifetime counters: no per-game history, and no void counter. Other is everything
	 * that isn't melee, ranged or explosive (so void kills are part of it).
	 */
	static StatsView official(JsonElement e) {
		if (e == null || e.isJsonNull()) return null;
		JsonObject o = e.getAsJsonObject();
		StatsView v = new StatsView();
		v.games = num(o, "games");
		v.wins = num(o, "wins");
		v.kills = num(o, "kills");
		v.deaths = num(o, "deaths");
		v.assists = num(o, "assists");
		v.melee = num(o, "melee");
		v.ranged = num(o, "ranged");
		v.explosive = num(o, "explosive");
		v.official = true;
		if (v.kills != null && v.melee != null && v.ranged != null && v.explosive != null) {
			v.other = Math.max(0, v.kills - v.melee - v.ranged - v.explosive);
		}
		return v;
	}

	private static Integer num(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e == null || e.isJsonNull() ? null : (int) Math.round(e.getAsDouble());
	}

	private static String str(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e == null || e.isJsonNull() ? null : e.getAsString();
	}

	private static boolean bool(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e != null && !e.isJsonNull() && e.getAsBoolean();
	}
}
