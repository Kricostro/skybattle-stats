import net.skybattlestats.core.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.GZIPInputStream;

/**
 * Replays MCC Island chat from Minecraft logs through the party tracking and prints every game with its party info.
 * Usage: java PartyReplay <yourName> <yyyy-mm-dd of the first log> <log files (.log or .log.gz), oldest first>...
 * Only chat while connected to MCC Island is fed in; times after midnight roll over to the next day.
 */
public class PartyReplay {
	public static void main(String[] a) throws Exception {
		String self = a[0];
		LocalDate day = LocalDate.parse(a[1]);
		ZoneId zone = ZoneId.of("Europe/Rome");
		Pattern chat = Pattern.compile("^\\[(\\d\\d):(\\d\\d):(\\d\\d)\\] \\[Render thread/INFO\\]: \\[System\\] \\[CHAT\\] (.*)$");
		Pattern connect = Pattern.compile("^\\[(\\d\\d):(\\d\\d):(\\d\\d)\\] \\[Render thread/INFO\\]: Connecting to (\\S+), \\d+$");
		Pattern time = Pattern.compile("^\\[(\\d\\d):(\\d\\d):(\\d\\d)\\]");

		SessionStats s = new SessionStats();
		PartyState party = new PartyState();
		List<GameRecord> done = new ArrayList<>();
		GameTracker t = new GameTracker(s, party, done::add);
		t.setSelf(self);
		boolean onIsland = false;
		long last = 0;
		LocalTime prev = null;
		int partyLines = 0;
		for (int f = 2; f < a.length; f++) {
			if (f > 2 && onIsland) { // a new log = Minecraft was restarted: the party is only in memory
				t.onDisconnect(last);
				onIsland = false;
				party.reset();
				System.out.println("---- restart (" + Path.of(a[f]).getFileName() + ")");
			}
			for (String l : read(Path.of(a[f]))) {
				Matcher tm = time.matcher(l);
				if (!tm.find()) continue;
				LocalTime lt = LocalTime.of(Integer.parseInt(tm.group(1)), Integer.parseInt(tm.group(2)), Integer.parseInt(tm.group(3)));
				if (prev != null && lt.isBefore(prev.minusHours(1))) day = day.plusDays(1);
				prev = lt;
				long now = LocalDateTime.of(day, lt).atZone(zone).toInstant().toEpochMilli();
				Matcher cm = connect.matcher(l);
				if (cm.matches()) {
					boolean island = cm.group(4).toLowerCase(Locale.ROOT).contains("mccisland");
					if (onIsland && !island) t.onDisconnect(now);
					onIsland = island;
					continue;
				}
				Matcher m = chat.matcher(l);
				if (!m.matches() || !onIsland) continue;
				t.tick(now);
				last = now;
				String text = m.group(4).replace("\\n", "\n");
				t.onMessage(text, now);
				for (String line : ChatParser.lines(text)) {
					PartyState probe = new PartyState();
					probe.setSelf(self);
					if (!probe.onLine(line, now)) continue;
					partyLines++;
					System.out.printf("   %s %s %-66s -> party=%s members=%s%n", t.inGame() ? "G" : " ", lt, cut(line, 66),
							party.inParty(), party.members());
				}
			}
		}
		t.tick(last + 60_000);
		t.onDisconnect(last + 60_000);
		System.out.println("party messages: " + partyLines);
		for (GameRecord g : done) {
			System.out.printf("GAME %s %-7s team=%-7s party=%-5s joinedDuring=%-5s members=%s%n",
					Instant.ofEpochMilli(g.startedAt).atZone(zone).toLocalDateTime().toString().replace('T', ' '),
					g.lobby().label, g.teamName, g.inParty && !g.plobby(), g.partyJoinedDuringGame, g.plobby() ? "[]" : g.partyMembers);
		}
	}

	private static String cut(String s, int n) {
		return s.length() <= n ? s : s.substring(0, n - 1) + "…";
	}

	private static List<String> read(Path p) throws IOException {
		InputStream in = Files.newInputStream(p);
		if (p.toString().endsWith(".gz")) in = new GZIPInputStream(in);
		try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			List<String> out = new ArrayList<>();
			for (String l; (l = r.readLine()) != null; ) out.add(l);
			return out;
		}
	}
}
