import net.skybattlestats.core.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;

public class ReplayLog {
  public static void main(String[] a) throws Exception {
    String self = a[1];
    SessionStats s = new SessionStats(); PartyState p = new PartyState();
    List<GameRecord> done = new ArrayList<>();
    GameTracker t = new GameTracker(s, p, done::add);
    t.setSelf(self);
    Pattern line = Pattern.compile("^\\[(\\d\\d):(\\d\\d):(\\d\\d)\\] \\[Render thread/INFO\\]: \\[System\\] \\[CHAT\\] (.*)$");
    LocalDate day = LocalDate.now(); // log lines only have the time of day
    long last = 0;
    for (String l : Files.readAllLines(Path.of(a[0]))) {
      Matcher m = line.matcher(l); if (!m.matches()) continue;
      long now = LocalDateTime.of(day, LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)))).atZone(ZoneId.of("Europe/Rome")).toInstant().toEpochMilli();
      if (now == 0) continue;
      if (last == 0) s.onIslandJoin(now);
      t.tick(now); last = now;
      t.onMessage(m.group(4).replace("\\n", "\n"), now);
    }
    t.tick(last + 60_000); t.onDisconnect(last + 60_000); s.onIslandLeave(last + 60_000);
    for (GameRecord g : done) {
      System.out.printf("GAME %s start=%s dur=%ds play=%ds kills=%d summaryElim=%s assists=%s(events %d) death=%s placement=%s team=%s/%s score=%s survived=%s outlivedP=%s outlivedT=%s party=%s %s leftEarly=%s%n",
        g.clientGameId.toString().substring(0,8), Instant.ofEpochMilli(g.startedAt).atZone(ZoneId.of("Europe/Rome")).toLocalTime(), (g.endedAt-g.startedAt)/1000, g.playMillis()/1000,
        g.kills.size(), g.summaryEliminations, g.assists, g.assistEvents, g.death==null?"-":(g.death.category()+" by "+g.death.killer()),
        g.placement, g.teamName, g.teamScore, g.score, g.survivedSeconds, g.playersOutlived, g.teamsOutlived, g.inParty, g.partyMembers, g.leftEarly);
      for (GameRecord.Kill k : g.kills) System.out.printf("    kill %-16s %-9s %s%n", k.victim(), k.category().id, k.detail()==null?"":k.detail());
    }
    StatsView v = s.view(false, null, last + 60_000), pv = s.view(true, null, last + 60_000);
    System.out.printf("SESSION (public) games=%d wins=%d kills=%d deaths=%d assists=%d kdr=%.2f kpg=%.2f best=%d partyKills=%d island=%ds sb=%ds avgSurv=%s%n",
      v.games, v.wins, v.kills, v.deaths, v.assists, v.kdr(), v.killsPerGame(), v.bestGame, v.partyKills, s.islandMillis(last+60_000)/1000, v.playMillis/1000, v.avgSurvivedSeconds);
    for (KillCategory c : KillCategory.values()) System.out.printf("  %s=%d", c.id, v.typeCount(c)); System.out.println();
    v.otherDetails.forEach((d, n) -> System.out.printf("  other.%s=%d", d, n)); System.out.println();
    System.out.printf("SESSION (plobby) games=%d kills=%d%n", pv.games, pv.kills);
    // What "Last games" shows, and each game's details (as in the menu)
    for (StatsView.RecentGame r : v.recent) {
      String outcome = r.died() ? "died" : r.leftEarly() ? "left" : "lived";
      String team = r.placement() != null ? r.placement() + "" : r.teamsOutlived() != null ? "Out" : "-";
      String death = !r.died() ? (r.leftEarly() ? "left before the end" : "nobody got you")
          : r.death() == null ? "died" : (r.death().killer() == null ? "died" : "killed by " + r.death().killer()) + " · " + KillCategory.howLabel(r.death().category(), r.death().detail());
      System.out.printf("LAST %s UTC  %d kills  %s%s | team=%s lived=%ss game=%ss assists=%s | %s%n",
        Instant.ofEpochMilli(r.startedAt()).atZone(ZoneOffset.UTC).toLocalTime(), r.kills(), outcome, r.inParty() ? " (party)" : "",
        team, r.survivedSeconds(), r.gameSeconds() == null ? "-" : r.gameSeconds(), r.assists(), death);
      for (StatsView.KillInfo k : r.killList()) System.out.printf("        %-16s %s%n", k.victim(), KillCategory.howLabel(k.category(), k.detail()));
    }
    if (a.length > 2) { StringBuilder sb = new StringBuilder("["); for (int i=0;i<done.size();i++){ if(i>0)sb.append(','); sb.append(done.get(i).toJson("test")); } Files.writeString(Path.of(a[2]), sb.append(']').toString()); }
  }
}
