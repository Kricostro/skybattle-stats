package net.skybattlestats.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * Tracks whether the player is in a party, and who else is in it, from MCC Island's party chat messages
 * (wording checked against real chat logs).
 * <p>
 * Besides joins and leaves, anything that only shows up while you're in a party counts: party chat, "Your party is
 * not ready to re-queue", "Teleporting you to be with your fellow party members", and so on. That finds a party the
 * mod didn't see being made (e.g. after Minecraft was restarted). The backend also asks MCC Island at upload, and
 * its answer corrects this too (see {@link #serverSays}).
 */
public final class PartyState {
	/** "You have joined the party." names no leader: a "Name invites you to their party!" this recent is used. */
	private static final long INVITE_VALID_MS = 5 * 60_000;
	private static final int MAX_MEMBERS = 16;

	private record Member(String name, long since) {
	}

	private boolean inParty;
	/**
	 * Chat showed the whole party being made (you invited them), so the member list is complete: when the last one
	 * leaves, you're on your own. A party found some other way may have members the mod never heard of.
	 */
	private boolean complete;
	/** The others in the party (never you), by lower-case name. since = when they joined, 0 = before the mod saw it. */
	private final Map<String, Member> members = new LinkedHashMap<>();
	/** Members who went offline: still in the party for now, but not playing with you. Back when they come online. */
	private final Map<String, Member> offline = new LinkedHashMap<>();
	/** Last time chat showed that you're in a party. */
	private long lastProofAt;
	/** When you left MCC Island, -1 while you're on it. */
	private long leftIslandAt = -1;
	/** When you joined or made this party, 0 = it already existed when the mod found it. */
	private long formedAt;
	private long lastChangeAt;
	private String self = "";
	private String lastInviter;
	private long lastInviteAt;

	public synchronized void setSelf(String username) {
		self = username == null ? "" : username;
		members.remove(self.toLowerCase(Locale.ROOT));
	}

	/** Returns true if the line was a party message. */
	public synchronized boolean onLine(String line, long now) {
		boolean partyMessage = readLine(line, now);
		if (partyMessage && inParty) lastProofAt = now;
		return partyMessage;
	}

	private boolean readLine(String line, long now) {
		Matcher m;
		if ((m = ChatParser.CAME_ONLINE.matcher(line)).matches()) {
			Member back = offline.remove(key(m.group(1)));
			if (back != null && inParty) {
				members.put(key(back.name()), back);
				lastChangeAt = now;
			}
			return false; // a friend notice, not a party message
		}
		if ((m = ChatParser.PARTY_CHAT.matcher(line)).matches()) {
			present(now);
			found(m.group(1), now);
			return true;
		}
		// "You left the party." also looks like "Name left the party.", so the messages about you come first.
		if (ChatParser.PARTY_YOU_LEFT.matcher(line).matches()) {
			left(now);
			return true;
		}
		if ((m = ChatParser.PARTY_INVITE.matcher(line)).matches()) {
			lastInviter = m.group(1);
			lastInviteAt = now;
			return true;
		}
		if ((m = ChatParser.PARTY_YOU_JOINED.matcher(line)).matches()) {
			joined(m.group(1) != null ? m.group(1) : recentInviter(now), now);
			return true;
		}
		if (ChatParser.PARTY_JOINED_LEFT_QUEUE.matcher(line).matches()) {
			if (!inParty) joined(recentInviter(now), now);
			return true;
		}
		if ((m = ChatParser.PARTY_MEMBER_JOINED.matcher(line)).matches()) {
			String name = m.group(1);
			if (isSelf(name)) {
				joined(recentInviter(now), now);
			} else {
				if (!inParty) { // someone accepted your invite: you lead a new party
					inParty = true;
					complete = true;
					members.clear();
					offline.clear();
					formedAt = now;
				}
				offline.remove(key(name));
				members.put(key(name), new Member(name, now));
				trim();
				lastChangeAt = now;
			}
			return true;
		}
		if ((m = ChatParser.PARTY_MEMBER_LEFT.matcher(line)).matches()) {
			if (isSelf(m.group(1))) left(now);
			else removeMember(m.group(1), now);
			return true;
		}
		if ((m = ChatParser.PARTY_MEMBER_OFFLINE.matcher(line)).matches()) {
			present(now);
			Member gone = members.remove(key(m.group(1)));
			offline.put(key(m.group(1)), gone != null ? gone : new Member(m.group(1), 0));
			lastChangeAt = now;
			return true;
		}
		if ((m = ChatParser.PARTY_LEADER.matcher(line)).matches()) {
			present(now);
			found(m.group(1), now);
			return true;
		}
		if (ChatParser.PARTY_PRESENT.matcher(line).matches()) {
			present(now);
			return true;
		}
		return ChatParser.PARTY_INVITED_OTHER.matcher(line).matches(); // no party until they join
	}

	/** A message that only comes in a party: if the mod didn't know, the party already existed. */
	private void present(long now) {
		if (inParty) return;
		inParty = true;
		complete = false;
		members.clear();
		offline.clear();
		formedAt = 0;
		lastChangeAt = now;
	}

	/** A member seen in party chat or a leader message (not a join): they were already in the party. */
	private void found(String name, long now) {
		if (name == null || isSelf(name)) return;
		String k = key(name);
		Member back = offline.remove(k); // talking again: they're back
		if (back != null) members.putIfAbsent(k, back);
		Member old = members.get(k);
		if (old != null) {
			if (!old.name().equals(name)) members.put(k, new Member(name, old.since()));
			return;
		}
		members.put(k, new Member(name, 0));
		complete = false; // someone the mod hadn't heard of
		trim();
		lastChangeAt = now;
	}

	private void joined(String leader, long now) {
		inParty = true;
		complete = false; // the others already in the party aren't announced
		members.clear();
		offline.clear();
		formedAt = now;
		if (leader != null && !isSelf(leader)) members.put(key(leader), new Member(leader, now));
		lastChangeAt = now;
	}

	private void left(long now) {
		inParty = false;
		complete = false;
		members.clear();
		offline.clear();
		formedAt = 0;
		lastChangeAt = now;
	}

	private void removeMember(String name, long now) {
		members.remove(key(name));
		offline.remove(key(name));
		if (complete && members.isEmpty() && offline.isEmpty()) {
			inParty = false;
			complete = false;
			formedAt = 0;
		}
		lastChangeAt = now;
	}

	/**
	 * MCC Island's own answer, which the backend asked for at {@code askedAt}: whether you're in a party and with
	 * whom. Ignored if chat has said something about the party since then (chat is quicker).
	 */
	public synchronized void serverSays(boolean active, List<String> names, long askedAt, long now) {
		if (lastProofAt >= askedAt || lastChangeAt >= askedAt) return;
		if (!active) {
			if (inParty) left(now);
			return;
		}
		present(now);
		if (names.isEmpty()) return;
		Set<String> listed = new HashSet<>();
		for (String name : names) listed.add(key(name));
		if (members.keySet().retainAll(listed)) lastChangeAt = now; // left without a message
		offline.keySet().retainAll(listed);
		for (String name : names) if (!offline.containsKey(key(name))) found(name, now);
		complete = true; // that's everyone
	}

	private String recentInviter(long now) {
		return lastInviter != null && now - lastInviteAt < INVITE_VALID_MS ? lastInviter : null;
	}

	private void trim() {
		while (members.size() > MAX_MEMBERS) members.remove(members.keySet().iterator().next());
	}

	private boolean isSelf(String name) {
		return !self.isEmpty() && self.equalsIgnoreCase(name);
	}

	private static String key(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	public synchronized boolean inParty() {
		return inParty;
	}

	/** Everyone else in the party right now. */
	public synchronized List<String> members() {
		List<String> out = new ArrayList<>();
		for (Member m : members.values()) out.add(m.name());
		return out;
	}

	/** The others who were already in the party at this time (people who joined later weren't in that game). */
	public synchronized List<String> membersBefore(long time) {
		List<String> out = new ArrayList<>();
		for (Member m : members.values()) if (m.since() < time) out.add(m.name());
		return out;
	}

	/** When you joined or made the current party; 0 if it already existed when the mod found it. */
	public synchronized long formedAt() {
		return formedAt;
	}

	public synchronized long lastChangeAt() {
		return lastChangeAt;
	}

	public synchronized void reset() {
		inParty = false;
		complete = false;
		members.clear();
		offline.clear();
		formedAt = 0;
		lastInviter = null;
	}

	/** You left MCC Island (disconnected, or joined another server). */
	public synchronized void onIslandLeave(long now) {
		leftIslandAt = now;
	}

	/**
	 * You joined MCC Island, or moved to another of its servers (that happens at every game). Only being away for
	 * longer than {@code forgetAfterMs} ends the party.
	 */
	public synchronized void onIslandJoin(long now, long forgetAfterMs) {
		if (leftIslandAt > 0 && now - leftIslandAt > forgetAfterMs) reset();
		leftIslandAt = -1;
	}

	// ---- kept across a quick restart of Minecraft (MCC Island keeps you in your party for a while)

	public synchronized Properties save(long now) {
		Properties p = new Properties();
		p.setProperty("savedAt", Long.toString(now));
		p.setProperty("inParty", Boolean.toString(inParty));
		p.setProperty("complete", Boolean.toString(complete));
		p.setProperty("formedAt", Long.toString(formedAt));
		int i = 0;
		for (Member m : members.values()) {
			p.setProperty("member." + i, m.name());
			p.setProperty("since." + i, Long.toString(m.since()));
			i++;
		}
		return p;
	}

	/** Restores a saved party if it was saved less than maxAgeMs ago. Returns true if it did. */
	public synchronized boolean load(Properties p, long now, long maxAgeMs) {
		try {
			long savedAt = Long.parseLong(p.getProperty("savedAt", "0"));
			if (savedAt <= 0 || now - savedAt > maxAgeMs || now < savedAt - 60_000) return false;
			if (!Boolean.parseBoolean(p.getProperty("inParty"))) return false;
			Map<String, Member> loaded = new LinkedHashMap<>();
			for (int i = 0; i < MAX_MEMBERS; i++) {
				String name = p.getProperty("member." + i);
				if (name == null) break;
				if (!name.matches("[A-Za-z0-9_]{1,16}")) continue;
				loaded.put(key(name), new Member(name, Long.parseLong(p.getProperty("since." + i, "0"))));
			}
			inParty = true;
			complete = Boolean.parseBoolean(p.getProperty("complete"));
			formedAt = Long.parseLong(p.getProperty("formedAt", "0"));
			members.clear();
			offline.clear();
			members.putAll(loaded);
			members.remove(key(self));
			lastChangeAt = now;
			leftIslandAt = savedAt;
			return true;
		} catch (RuntimeException e) {
			return false;
		}
	}
}
