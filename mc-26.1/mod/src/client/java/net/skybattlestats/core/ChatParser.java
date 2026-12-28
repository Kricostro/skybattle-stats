package net.skybattlestats.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns MCC Island chat text into plain lines and recognises the Sky Battle messages we care about.
 * No Minecraft classes here, so it can be tested on its own against real logs.
 */
public final class ChatParser {
	private ChatParser() {
	}

	private static final String NAME = "([A-Za-z0-9_]{1,16})";

	/** A death-feed line: who died, who got the kill (may be null), and how. */
	public record DeathLine(String victim, String killer, KillCategory category, String detail, String raw) {
	}

	private record DeathPattern(Pattern pattern, KillCategory category, String detail, boolean hasKiller) {
	}

	private static DeathPattern p(String regex, KillCategory c, String detail, boolean hasKiller) {
		return new DeathPattern(Pattern.compile(regex), c, detail, hasKiller);
	}

	// Order matters: specific phrasings first.
	private static final List<DeathPattern> DEATH_PATTERNS = List.of(
			p("^" + NAME + " was slain by " + NAME + "\\.$", KillCategory.MELEE, null, true),
			p("^" + NAME + " was shot by " + NAME + "\\.$", KillCategory.RANGED, null, true),
			p("^" + NAME + " was blown up by " + NAME + "\\.$", KillCategory.EXPLOSIVE, null, true),
			p("^" + NAME + " didn't want to live in the same world as " + NAME + "\\.$", KillCategory.VOID, null, true),
			p("^" + NAME + " was spleefed by " + NAME + "\\.$", KillCategory.OTHER, KillCategory.SPLEEF, true),
			p("^" + NAME + " was cleansed by " + NAME + "\\.$", KillCategory.OTHER, KillCategory.CLEANSING_ORB, true),
			p("^" + NAME + " logged out to get away from " + NAME + "\\.$", KillCategory.OTHER, KillCategory.COMBAT_LOG, true),
			p("^" + NAME + " suffocated in a wall whilst fighting " + NAME + "\\.$", KillCategory.OTHER, KillCategory.SUFFOCATION, true),
			p("^" + NAME + " hit the ground too hard whilst trying to escape " + NAME + "\\.$", KillCategory.OTHER, KillCategory.FALL, true),
			p("^" + NAME + " was eliminated with magic by " + NAME + "\\.$", KillCategory.OTHER, KillCategory.MAGIC, true),
			p("^" + NAME + " tried to swim in lava to escape " + NAME + "\\.$", KillCategory.OTHER, KillCategory.LAVA, true),
			p("^" + NAME + " was hooked to death by " + NAME + "\\.$", KillCategory.OTHER, KillCategory.HOOK, true),
			// Item kills: "X was hit by Y's [Orb of Cleansing: 6]." / "...Y's [Quick Timed Orb of Poison: 4.5 5]."
			p("^" + NAME + " was hit by " + NAME + "'s \\[[^\\]]*Cleansing[^\\]]*]\\.$", KillCategory.OTHER, KillCategory.CLEANSING_ORB, true),
			p("^" + NAME + " was hit by " + NAME + "'s \\[.*]\\.$", KillCategory.OTHER, KillCategory.UNKNOWN, true),
			// No killer credited:
			p("^" + NAME + " fell out of the world\\.$", KillCategory.VOID, null, false),
			p("^" + NAME + " was spleefed\\.$", KillCategory.OTHER, KillCategory.SPLEEF, false),
			p("^" + NAME + " hit the ground too hard\\.$", KillCategory.OTHER, KillCategory.FALL, false),
			p("^" + NAME + " suffocated in a wall\\.$", KillCategory.OTHER, KillCategory.SUFFOCATION, false),
			p("^" + NAME + " logged out\\.$", KillCategory.OTHER, KillCategory.COMBAT_LOG, false),
			p("^" + NAME + " was cleansed\\.$", KillCategory.OTHER, KillCategory.CLEANSING_ORB, false),
			p("^" + NAME + " tried to swim in lava\\.$", KillCategory.OTHER, KillCategory.LAVA, false),
			p("^" + NAME + " died\\.$", KillCategory.OTHER, KillCategory.UNKNOWN, false)
	);

	// Fallback for rare kill-feed phrasings we haven't seen yet ("<victim> ... by/as/from/fighting/escape <killer>.",
	// or "... <killer>'s [item]."): counted as Other.
	private static final Pattern UNKNOWN_KILL = Pattern.compile(
			"^" + NAME + " (?:was|didn't|got|went|tried|walked|hit|fell|suffocated|logged|drowned|burned|experienced|died)\\b[^:\\[]*?"
					+ "\\b(?:by|as|from|fighting|escape) " + NAME + "(?:'s \\[.*])?\\.$");
	/** A weapon with a kill tracker adds " using [Bow] (581)" to the kill message. */
	private static final Pattern USING_ITEM = Pattern.compile(" using \\[[^\\]]*](?: \\([^)]*\\))?(?=\\.$)");

	private static final Pattern PLAYER_CHAT = Pattern.compile("^(?:\\[[^\\]]*] ?)?\\S+: ");
	private static final Pattern TRAILING_POINTS = Pattern.compile("\\s*\\[\\+\\d+]$");
	private static final Pattern PRIVATE_USE = Pattern.compile("[\\uE000-\\uF8FF]|[\\x{F0000}-\\x{10FFFF}]");

	/** " [x2]": a repeat counter some clients add to a repeated chat message. */
	private static final Pattern REPEAT_SUFFIX = Pattern.compile(" \\[x\\d+]$");

	private static final Pattern SPACES = Pattern.compile("\\s+");

	/** Removes MCC Island's icon glyphs and returns the non-empty, trimmed lines of a message. */
	public static List<String> lines(String text) {
		String cleaned = PRIVATE_USE.matcher(text).replaceAll("").replace("[]", "").replace("()", "");
		List<String> out = new ArrayList<>();
		for (String line : cleaned.split("\n")) {
			String t = REPEAT_SUFFIX.matcher(SPACES.matcher(line).replaceAll(" ").trim()).replaceAll("");
			if (!t.isEmpty()) out.add(t);
		}
		return out;
	}

	/** Parses one cleaned line as a kill-feed message, or returns null. */
	public static DeathLine parseDeath(String line) {
		String original = TRAILING_POINTS.matcher(line).replaceAll("");
		String l = USING_ITEM.matcher(original).replaceAll("");
		if (PLAYER_CHAT.matcher(l).find()) return null; // "Name: message" is player chat, not the kill feed
		for (DeathPattern dp : DEATH_PATTERNS) {
			Matcher m = dp.pattern.matcher(l);
			if (m.matches()) {
				return new DeathLine(m.group(1), dp.hasKiller ? m.group(2) : null, dp.category, dp.detail, original);
			}
		}
		Matcher m = UNKNOWN_KILL.matcher(l);
		if (m.matches() && !m.group(1).equalsIgnoreCase(m.group(2))) {
			return new DeathLine(m.group(1), m.group(2), KillCategory.OTHER, KillCategory.UNKNOWN, original);
		}
		return null;
	}

	// ---- game flow

	public static final Pattern GAME_STARTED = Pattern.compile("^Game Started!$");
	public static final Pattern GAME_OVER = Pattern.compile("^Game Over!$");
	public static final Pattern WINS_THE_GAME = Pattern.compile("^(.+) wins the game!$");

	/** "Kricostro, you were eliminated. (Score: 24)" / "Kricostro, you survived the battle! (Score: 312)" */
	public static final Pattern PERSONAL_ELIMINATED = Pattern.compile("^" + NAME + ", you were eliminated\\. \\(Score: ([\\d,]+)\\)$");
	public static final Pattern PERSONAL_SURVIVED = Pattern.compile("^" + NAME + ", you survived the battle! \\(Score: ([\\d,]+)\\)$");
	/** "Yellow Team, you finished 1st! (Score: 430)" / "Orange Team, you were eliminated. (Score: 312)" */
	public static final Pattern TEAM_FINISHED = Pattern.compile("^([A-Za-z]+(?: [A-Za-z]+)?) Team, you finished (\\d+)(?:st|nd|rd|th)! \\(Score: ([\\d,]+)\\)$");
	public static final Pattern TEAM_ELIMINATED = Pattern.compile("^([A-Za-z]+(?: [A-Za-z]+)?) Team, you were eliminated\\. \\(Score: ([\\d,]+)\\)$");

	public static final Pattern SURVIVED_FOR = Pattern.compile("^Survived for (?:(\\d+)m ?)?(?:(\\d+)s)?\\.$");
	public static final Pattern OUTLIVED_PLAYERS = Pattern.compile("^Outlived (\\d+) player\\(s\\)\\.$");
	public static final Pattern OUTLIVED_TEAMS = Pattern.compile("^Outlived (\\d+) team\\(s\\)\\.$");
	public static final Pattern ELIMINATED_COUNT = Pattern.compile("^Eliminated (\\d+) player\\(s\\)\\.$");
	public static final Pattern ASSISTS_COUNT = Pattern.compile("^Achieved (\\d+) assist\\(s\\)\\.$");
	/** "20 players remain!" / "Only 5 players remain!": announced to everyone in the game at certain numbers. */
	public static final Pattern PLAYERS_REMAIN = Pattern.compile("^(?:Only )?(\\d{1,3}) players? remain!$");
	/** "Lime Team was eliminated." (any team) */
	public static final Pattern TEAM_OUT = Pattern.compile("^([A-Za-z]+(?: [A-Za-z]+)?) Team was eliminated[.!]$");
	/** A line of the final standings, e.g. "2. Red Team ........ 1,204" */
	public static final Pattern TEAM_STANDING = Pattern.compile("^\\d{1,2}\\. ([A-Za-z]+(?: [A-Za-z]+)?) Team\\b.*$");
	public static final Pattern ASSIST_EVENT = Pattern.compile("^You assisted in eliminating " + NAME + "!$");

	// ---- party (MCC Island's exact wording, checked against real chat logs)

	/** "Name invites you to their party!" (a clickable [>] follows) */
	public static final Pattern PARTY_INVITE = Pattern.compile("^" + NAME + " invites you to their party!.*$");
	/** "You have joined the party." */
	public static final Pattern PARTY_YOU_JOINED = Pattern.compile("^You (?:have )?joined (?:the|" + NAME + "'s) party[.!]?(?: .*)?$");
	/** "You left the queue because the party you joined is not in queue." (comes right after joining a party) */
	public static final Pattern PARTY_JOINED_LEFT_QUEUE = Pattern.compile("^You left the queue because the party you joined is not in queue[.!]?$");
	/** "Name has joined the party." */
	public static final Pattern PARTY_MEMBER_JOINED = Pattern.compile("^" + NAME + " (?:has )?joined (?:the|your) party[.!]?$");
	/** "Name leaves the party." / "Name has been removed from the party." */
	public static final Pattern PARTY_MEMBER_LEFT = Pattern.compile("^" + NAME
			+ " (?:leaves|left|has left|has been removed from|has been kicked from|was removed from|was kicked from) (?:the|your) party[.!]?$");
	/** "Name has gone offline, making you the new party leader." */
	public static final Pattern PARTY_MEMBER_OFFLINE = Pattern.compile("^" + NAME + " has gone offline, making you the new party leader[.!]?$");
	/** "Name has been promoted to party leader." / "Name has made you the party leader." */
	public static final Pattern PARTY_LEADER = Pattern.compile("^" + NAME + " (?:has been promoted to party leader|has made you the party leader)[.!]?$");
	/** "[Party] Name: message" (party chat; the message can be empty, e.g. only an emoji) */
	public static final Pattern PARTY_CHAT = Pattern.compile("^\\[Party] " + NAME + ":(?: .*)?$");
	/** "[Party] …" and "[Plobby] …": chat channels only the server can put in front of a message. */
	private static final Pattern CHANNEL_CHAT = Pattern.compile("^\\[(?:Party|Plobby)] .*", Pattern.CASE_INSENSITIVE);

	/**
	 * The one line of a player's chat message that says something about the player's party or private lobby, or null.
	 * Everything else players write is ignored (nobody can fake a kill or a game by typing it).
	 */
	public static String channelLine(String chatMessage) {
		List<String> lines = lines(chatMessage);
		return !lines.isEmpty() && CHANNEL_CHAT.matcher(lines.get(0)).matches() ? lines.get(0) : null;
	}

	/** "Name has come online!" (a friend; the icon in front is already removed) */
	public static final Pattern CAME_ONLINE = Pattern.compile("^" + NAME + " has come online!$");
	/** You aren't in a party (any more). */
	public static final Pattern PARTY_YOU_LEFT = Pattern.compile(
			"^(?:You (?:have )?(?:left|been removed from|been kicked from|were removed from|were kicked from) the party"
					+ "|The party (?:has been|was) disbanded"
					+ "|Your party (?:has been|was) disbanded"
					+ "|You left the queue because you left the party you were in"
					+ "|You are not in a party)[.!]?$");
	/** Messages that only come while you're in a party. */
	public static final Pattern PARTY_PRESENT = Pattern.compile(
			"^(?:Your party is not ready to re-queue"
					+ "|Teleporting you to be with your fellow party members"
					+ "|You have sent a teleport request to all party members"
					+ "|You left the queue because (?:a party member left the network|your party leader changed|a new player joined your party)"
					+ "|You are now in the Party chat"
					+ "|You're now talking in Party chat"
					+ "|One or more members in your party are currently offline"
					+ "|Your party is full)[.!]*$");
	/** "Name has been invited to your party." (no party yet until they join) */
	public static final Pattern PARTY_INVITED_OTHER = Pattern.compile("^" + NAME + " has been invited to your party[.!]?$");

	// ---- plobby (private lobby)

	/** "[Plobby] Name: message" chat, or "Name has joined the Private Lobby. (2/40)" */
	public static final Pattern PLOBBY_HINT = Pattern.compile("^\\[Plobby].*|.*\\bjoined the Private Lobby\\b.*", Pattern.CASE_INSENSITIVE);
	public static final Pattern PLOBBY_LEFT = Pattern.compile("^You (?:have )?(?:left|been removed from|been kicked from|were kicked from) the Private Lobby.*|^The Private Lobby (?:has been|was) (?:closed|disbanded).*", Pattern.CASE_INSENSITIVE);

	/** Sidebar title with icons removed, e.g. "MCCI: SKY BATTLE (Plobby)". */
	public static String plain(String text) {
		return PRIVATE_USE.matcher(text).replaceAll("").replaceAll("\\s+", " ").trim();
	}

	/** First line of a game's intro banner, e.g. "Sky Battle". */
	public static final String SKY_BATTLE_TITLE = "Sky Battle";
	public static final Set<String> OTHER_GAME_TITLES = Set.of(
			"battle box", "hole in the wall", "tgttos", "to get to the other side", "parkour warrior",
			"parkour warrior survivor", "parkour warrior dojo", "dynaball", "rocket spleef", "rocket spleef rush",
			"fishing", "hitw");

	/**
	 * Sidebar line with the player count, e.g. "PLAYERS REMAINING: 24/32". The second number is how many
	 * players the game started with: about 32 in regular Sky Battle, 16 or fewer in Mini Sky Battle.
	 */
	public static final Pattern SIDEBAR_PLAYERS = Pattern.compile(
			"(?i)\\bplayers?(?: remaining| alive| left)?\\s*:?\\s*(\\d{1,3})\\s*/\\s*(\\d{1,3})");

	/** The total from a sidebar player-count line ("24/32" -> 32), or 0 if the line isn't one. */
	public static int sidebarPlayerTotal(String line) {
		if (line == null) return 0;
		Matcher m = SIDEBAR_PLAYERS.matcher(plain(line));
		return m.find() ? Integer.parseInt(m.group(2)) : 0;
	}

	/** Sky Battle Solo isn't tracked at all. */
	public static boolean isOtherSkyBattleMode(String lowerTitle) {
		return lowerTitle.contains("solo");
	}

	/** Mini Sky Battle is tracked, separately from regular Sky Battle. */
	public static boolean isMiniTitle(String lowerTitle) {
		return lowerTitle.contains("mini");
	}

	/** Intro banner of regular or Mini Sky Battle ("Sky Battle" / "Mini Sky Battle"), not Solo. */
	public static boolean isSkyBattleIntro(List<String> lines) {
		if (lines.size() < 2) return false;
		String title = lines.get(0).toLowerCase(Locale.ROOT);
		String sb = SKY_BATTLE_TITLE.toLowerCase(Locale.ROOT);
		return (title.startsWith(sb) || title.startsWith("mini " + sb)) && !isOtherSkyBattleMode(title);
	}

	/** The intro banner says Mini Sky Battle. */
	public static boolean isMiniIntro(List<String> lines) {
		return isSkyBattleIntro(lines) && isMiniTitle(lines.get(0).toLowerCase(Locale.ROOT));
	}

	public static boolean isOtherGameIntro(List<String> lines) {
		if (lines.size() < 2) return false;
		String title = lines.get(0).toLowerCase(Locale.ROOT);
		return OTHER_GAME_TITLES.contains(title) || (title.contains("sky battle") && isOtherSkyBattleMode(title));
	}

	public static int parseInt(String s) {
		return Integer.parseInt(s.replace(",", ""));
	}

	/** "Survived for 3m 36s." -> 216 */
	public static Integer survivedSeconds(Matcher m) {
		int minutes = m.group(1) == null ? 0 : Integer.parseInt(m.group(1));
		int seconds = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
		return minutes * 60 + seconds;
	}
}
