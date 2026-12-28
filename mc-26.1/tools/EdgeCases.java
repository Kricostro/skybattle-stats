import net.skybattlestats.core.*;
import java.util.*;
public class EdgeCases {
  /** One player's chat, a second per line. */
  static class Sim {
    final SessionStats s = new SessionStats(); final List<GameRecord> done = new ArrayList<>();
    final GameTracker t = new GameTracker(s, new PartyState(), done::add); long n = 50_000_000; int dead;
    Sim() { t.setSelf("Kricostro"); }
    void chat(String... lines) { for (String l : lines) { t.tick(n += 1000); t.onMessage(l, n); } }
    void start() { t.onSidebarTitle("MCCI: SKY BATTLE", n); chat(" Sky Battle\n x", "[] Game Started!"); }
    void kill(String victim) { chat("[] " + victim + " was slain by Kricostro. [+52]"); }
    void deaths(int count) { for (int i = 0; i < count; i++) chat("[] Player" + (++dead) + " was slain by Someone."); }
    void leave() { t.onWorldChanged(n += 1000); }
    GameRecord last() { return done.get(done.size() - 1); }
  }
  static int fails = 0;
  static void check(String name, Object got, Object want) { boolean ok = Objects.equals(String.valueOf(got), String.valueOf(want)); if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + name + " -> " + got + (ok ? "" : "  (expected " + want + ")")); }
  public static void main(String[] a) {
    SessionStats s = new SessionStats(); PartyState p = new PartyState(); List<GameRecord> done = new ArrayList<>();
    GameTracker t = new GameTracker(s, p, done::add); t.setSelf("Kricostro");
    long now = 1_000_000;
    t.onMessage(" Sky Battle\n Fight with your team to survive as long as possible!", now);
    t.onMessage("[] Game Started!", now += 1000);
    check("game started", t.inGame(), true);
    t.onMessage("[] Bob was blown up by Kricostro. [+52]", now += 1000);
    t.onMessage("[] Alice was eliminated with magic by Kricostro using [Timed Orb of Harming-: 3 7].", now += 1000);
    t.onMessage("[] Carl was yeeted into orbit by Kricostro.", now += 1000);
    t.onMessage("Dave: lol Eve was slain by Kricostro.", now += 1000);
    t.onMessage("[] Bob was blown up by Kricostro. [+52]", now += 1000);
    check("kills (explosive, magic, unknown; chat + duplicate ignored)", t.current().kills.size(), 3);
    check("explosive", t.current().kills.get(0).category(), "EXPLOSIVE");
    check("magic -> other/magic", t.current().kills.get(1).category() + "/" + t.current().kills.get(1).detail(), "OTHER/magic");
    check("unknown phrasing -> other/unknown", t.current().kills.get(2).category() + "/" + t.current().kills.get(2).detail(), "OTHER/unknown");
    t.onMessage("[] Kricostro fell out of the world.", now += 1000);
    check("own void death without killer", t.current().death.category() + " killer=" + t.current().death.killer(), "VOID killer=null");
    t.onMessage("[] Kricostro, you were eliminated. (Score: 1,234)", now += 1000);
    check("score with comma", t.current().score, 1234);
    // Player leaves to Battle Box before the team summary
    t.onMessage(" Battle Box\n Some description", now += 5000);
    check("other game intro ends the Sky Battle game", t.inGame() + " games=" + done.size() + " leftEarly=" + done.get(0).leftEarly, "false games=1 leftEarly=false");
    t.onMessage("[] Game Started!", now += 1000);
    t.onMessage("[] Zed was slain by Kricostro.", now += 1000);
    check("Battle Box kills ignored", t.inGame() + " kills=" + s.view(false, null, now).kills, "false kills=3");
    // Party
    p.onLine("TesterPlay invites you to their party!>", now); p.onLine("You have joined the party.", now);
    check("joined party", p.inParty() + " " + p.members(), "true [TesterPlay]");
    p.onLine("nSample has joined the party.", now);
    check("member joined", p.members(), "[TesterPlay, nSample]");
    p.onLine("nSample has left the party.", now);
    check("member left", p.members(), "[TesterPlay]");
    p.onLine("You left the party.", now);
    check("left party", p.inParty(), false);
    p.onLine("You have joined the party.", now); p.onLine("The party has been disbanded.", now);
    check("disbanded", p.inParty(), false);
    // Game in a party, then left mid-game (world change before own summary)
    p.onLine("You have joined the party.", now);
    t.onMessage(" Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onMessage("Frank was shot by Kricostro.", now += 1000);
    t.onWorldChanged(now += 1000);
    GameRecord g = done.get(done.size()-1);
    check("left mid-game", "leftEarly=" + g.leftEarly + " party=" + g.inParty + " kills=" + g.kills.size(), "leftEarly=true party=true kills=1");
    check("session party kills", s.view(false, null, now).partyKills, 1);
    // Plobby: sidebar title decides; chat is the fallback
    t.onSidebarTitle("\uE001MCCI: SKY BATTLE (Plobby)", now += 1000);
    t.onMessage("\uE001 Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onMessage("Gina was slain by Kricostro.", now += 1000);
    check("live plobby kill not in public view", s.view(false, t.current(), now).kills + "/" + s.view(true, t.current(), now).kills, "4/1");
    t.onSidebarTitle("MCCI: SKY BATTLE (Plobby)", now += 1000);
    t.onMessage("Kricostro, you survived the battle! (Score: 50)", now += 1000);
    t.onMessage("Red Team, you finished 1st! (Score: 99)", now += 1000);
    t.tick(now += 5000);
    GameRecord pg = done.get(done.size()-1);
    check("plobby game recorded as plobby", pg.plobby() + " json=" + pg.toJson("t").contains("\"plobby\":true"), "true json=true");
    // (both public games above ended within their first 30 seconds, so they aren't games played)
    check("plobby kept out of public stats", s.view(false, null, now).games + " public / " + s.view(true, null, now).games + " plobby"
        + " / public kills " + s.view(false, null, now).kills, "0 public / 1 plobby / public kills 4");
    // Public sidebar after a plobby chat hint: sidebar wins
    t.onMessage("[Plobby] Kricostro: gg", now += 1000);
    t.onSidebarTitle("MCCI: SKY BATTLE", now += 1000);
    t.onMessage("\uE001 Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onWorldChanged(now += 60000);
    check("public sidebar beats old plobby chat", done.get(done.size()-1).plobby(), false);
    // Chat only (no Sky Battle sidebar seen): plobby join message marks the game
    t.onSidebarTitle("MCCI: HUB", now += 120000);
    t.onMessage("samplekid has joined the Private Lobby. (2/40)", now += 1000);
    t.onMessage("\uE001 Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onWorldChanged(now += 60000);
    check("chat-only plobby detection", done.get(done.size()-1).plobby(), true);
    // Mini Sky Battle is tracked, separately from Public (banner or sidebar title)
    int before = done.size();
    int publicKillsBefore = s.view(false, null, now).kills;
    t.onSidebarTitle("MCCI: SKY BATTLE", now += 1000);
    t.onMessage("\uE001 Mini Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onMessage("Hank was slain by Kricostro.", now += 1000);
    check("mini banner: game is mini", t.inGame() + " lobby=" + (t.inGame() ? t.current().lobby() : null), "true lobby=MINI");
    check("mini banner: live kill in Mini, not Public", s.view(Lobby.MINI, t.current(), now).kills + " public=" + s.view(false, t.current(), now).kills, "1 public=" + publicKillsBefore);
    t.onSidebarTitle("MCCI: SKY BATTLE", now += 1000);
    t.onMessage("\uE001 Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onSidebarTitle("MCCI: MINI SKY BATTLE", now += 1000);
    t.onMessage("Ivy was slain by Kricostro.", now += 1000);
    check("mini sidebar title: live game is mini", t.current().lobby(), "MINI");
    t.onWorldChanged(now += 1000);
    check("mini games recorded as mini", (done.size() - before) + " " + done.get(done.size()-2).lobby() + "/" + done.get(done.size()-1).lobby(), "2 MINI/MINI");
    check("mini kills stay out of Public", s.view(false, null, now).kills, publicKillsBefore);
    check("Mini session view", s.view(Lobby.MINI, null, now).kills + " kills, plobby=" + s.view(true, null, now).games + " games before", "2 kills, plobby=" + s.view(Lobby.PLOBBY, null, now).games + " games before");
    check("mini json flag", done.get(done.size()-1).toJson("t").contains("\"mini\":true") + " " + done.get(0).toJson("t").contains("\"mini\":false"), "true true");
    // Sky Battle Solo is never tracked either
    before = done.size();
    t.onMessage("\uE001 Sky Battle Solo\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onMessage("Jack was slain by Kricostro.", now += 1000);
    check("solo banner: no game", t.inGame(), false);
    t.onSidebarTitle("MCCI: SKY BATTLE", now += 1000);
    t.onMessage("\uE001 Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onSidebarTitle("MCCI: SKY BATTLE SOLOS", now += 1000);
    t.onWorldChanged(now += 1000);
    check("solo sidebar: game dropped", done.size() - before, 0);
    // Plobby games don't send party info
    p.onLine("You have joined the party.", now);
    t.onSidebarTitle("MCCI: SKY BATTLE (Plobby)", now += 1000);
    t.onMessage("\uE001 Sky Battle\n x", now += 1000); t.onMessage("Game Started!", now += 1000);
    t.onWorldChanged(now += 60000);
    String js = done.get(done.size()-1).toJson("t");
    check("plobby json has no party", js.contains("\"inParty\":false") && js.contains("\"partyMembers\":[]"), true);
    // --- Leaving a running game counts as a death (once); deaths in the first 30 seconds don't count
    {
      SessionStats s2 = new SessionStats(); PartyState p2 = new PartyState(); List<GameRecord> d2 = new ArrayList<>();
      GameTracker t2 = new GameTracker(s2, p2, d2::add); t2.setSelf("Kricostro");
      long n = 5_000_000;
      // 1) Disconnect 90 s into a game, alive, with a kill
      t2.onMessage(" Sky Battle\n x", n); t2.onMessage("Game Started!", n += 1000); long start1 = n;
      t2.onMessage("Hank was slain by Kricostro.", n += 20_000);
      t2.onDisconnect(n = start1 + 90_000);
      GameRecord a1 = d2.get(0);
      check("disconnect mid-game = death", a1.death.category() + "/" + a1.death.detail() + " killer=" + a1.death.killer() + " counts=" + a1.deathCounts(), "OTHER/disconnect killer=null counts=true");
      check("disconnect: time lived + leftEarly", a1.survivedSeconds + "s leftEarly=" + a1.leftEarly, "90s leftEarly=true");
      check("disconnect death in json", a1.toJson("t").contains("\"detail\":\"disconnect\""), true);
      // 2) Disconnecting again (reconnect, disconnect, world change) adds nothing
      t2.onDisconnect(n += 5000); t2.onWorldChanged(n += 5000); t2.onDisconnect(n += 5000);
      check("repeated disconnects: still 1 game, 1 death", d2.size() + " games, " + s2.view(false, null, n).deaths + " deaths", "1 games, 1 deaths");
      check("menu label", KillCategory.howLabel("other", "disconnect"), "Disconnected");
      // 3) Disconnect in the first 30 seconds: no death
      t2.onMessage(" Sky Battle\n x", n += 60_000); t2.onMessage("Game Started!", n += 1000);
      t2.onWorldChanged(n += 25_000);
      GameRecord a3 = d2.get(1);
      check("left in first 30 s: no death", (a3.death == null) + " leftEarly=" + a3.leftEarly + " deaths=" + s2.view(false, null, n).deaths, "true leftEarly=true deaths=1");
      // 4) Killed in the first 30 seconds: shown, not counted
      t2.onMessage(" Sky Battle\n x", n += 60_000); t2.onMessage("Game Started!", n += 1000);
      t2.onMessage("Kricostro was slain by Ivan.", n += 12_000);
      check("live early death not counted", s2.view(false, t2.current(), n).deaths, 1);
      t2.onMessage("Kricostro, you were eliminated. (Score: 5)", n += 1000);
      t2.onWorldChanged(n += 30_000);
      GameRecord a4 = d2.get(2);
      check("early death kept, not counted", "killer=" + a4.death.killer() + " counts=" + a4.deathCounts() + " deaths=" + s2.view(false, null, n).deaths, "killer=Ivan counts=false deaths=1");
      StatsView.RecentGame r4 = s2.view(false, null, n).recent.get(0);
      check("early death still shows as died", r4.died() + " " + r4.death().killer(), "true Ivan");
      // 5) Killed after 30 s, then leaves while spectating: one real death, no disconnect death
      t2.onMessage(" Sky Battle\n x", n += 60_000); t2.onMessage("Game Started!", n += 1000);
      t2.onMessage("Kricostro was shot by Jill.", n += 45_000);
      t2.onDisconnect(n += 20_000);
      GameRecord a5 = d2.get(3);
      check("real death then disconnect", a5.death.killer() + " " + a5.death.category() + " deaths=" + s2.view(false, null, n).deaths, "Jill RANGED deaths=2");
      // 6) Alive when the game ends, then moved to the lobby before the mod closed the game: no death
      t2.onMessage(" Sky Battle\n x", n += 60_000); t2.onMessage("Game Started!", n += 1000);
      t2.onMessage("Game Over!", n += 200_000);
      t2.onWorldChanged(n += 2000);
      check("game over seen, then moved: no death", (d2.get(4).death == null) + " deaths=" + s2.view(false, null, n).deaths, "true deaths=2");
      // 7) The mod lost track (next game started): no death
      t2.onMessage(" Sky Battle\n x", n += 60_000); t2.onMessage("Game Started!", n += 1000);
      t2.onMessage(" Sky Battle\n x", n += 120_000);
      check("lost track: no death", (d2.get(5).death == null) + " leftEarly=" + d2.get(5).leftEarly, "true leftEarly=true");
      check("K/D uses counted deaths", s2.view(false, null, n).kills + " kills / " + s2.view(false, null, n).deaths + " deaths", "1 kills / 2 deaths");
      check("died or left in the first 30 s: not a game played", s2.view(false, null, n).games + " games (6 finished, 2 early)", "4 games (6 finished, 2 early)");
    }
    // --- Plobby games: none of the 30-second rules apply
    {
      SessionStats s3 = new SessionStats(); List<GameRecord> d3 = new ArrayList<>();
      GameTracker t3 = new GameTracker(s3, new PartyState(), d3::add); t3.setSelf("Kricostro");
      long n = 9_000_000;
      t3.onSidebarTitle("MCCI: SKY BATTLE (Plobby)", n);
      t3.onMessage(" Sky Battle\n x", n += 1000); t3.onMessage("Game Started!", n += 1000);
      t3.onMessage("Zoe was slain by Kricostro.", n += 4000);
      t3.onMessage("Kricostro was slain by Yan.", n += 4000);
      t3.onMessage("Kricostro, you were eliminated. (Score: 5)", n += 1000);
      t3.onWorldChanged(n += 20_000);
      GameRecord pa = d3.get(0);
      check("plobby: death at 8 s counts, game counts", pa.plobby() + " death=" + pa.deathCounts() + " game=" + pa.countsAsGame(), "true death=true game=true");
      t3.onSidebarTitle("MCCI: SKY BATTLE (Plobby)", n += 1000);
      t3.onMessage(" Sky Battle\n x", n += 1000); t3.onMessage("Game Started!", n += 1000);
      t3.onDisconnect(n += 10_000);
      GameRecord pb = d3.get(1);
      check("plobby: disconnect at 10 s = death", pb.death == null ? "no death" : pb.death.detail() + " counts=" + pb.deathCounts(), "disconnect counts=true");
      StatsView pv = s3.view(true, null, n);
      check("plobby view: 2 games, 2 deaths, 1 kill", pv.games + " games, " + pv.deaths + " deaths, " + pv.kills + " kill", "2 games, 2 deaths, 1 kill");
    }
    // 1.8.1: item kills, weapon trackers, deaths without a killer
    {
      SessionStats s2 = new SessionStats(); List<GameRecord> d2 = new ArrayList<>();
      GameTracker t2 = new GameTracker(s2, new PartyState(), d2::add); t2.setSelf("Kricostro");
      long n = 5_000_000;
      t2.onMessage(" Sky Battle\n x", n); t2.onMessage("[] Game Started!", n += 1000);
      t2.onMessage("[] longsamplesr was hit by Kricostro's [Quick Timed Orb of Poison: 4.5 5]. [+52]", n += 1000);
      t2.onMessage("[] sneaky was hit by Kricostro's [Orb of Cleansing: 6]. [+52]", n += 1000);
      t2.onMessage("[] Mountain was shot by Kricostro using [Bow] (581). [+52]", n += 1000);
      t2.onMessage("[] Other was shot by SomeoneElse using [Bow] (12). [+2]", n += 1000);
      GameRecord c = t2.current();
      check("poison orb kill -> other/unknown", c.kills.get(0).victim() + " " + c.kills.get(0).category() + "/" + c.kills.get(0).detail(), "longsamplesr OTHER/unknown");
      check("cleansing orb item kill", c.kills.get(1).category() + "/" + c.kills.get(1).detail(), "OTHER/cleansing_orb");
      check("bow with kill tracker -> ranged", c.kills.get(2).victim() + " " + c.kills.get(2).category() + " raw=" + c.kills.get(2).raw(), "Mountain RANGED raw=Mountain was shot by Kricostro using [Bow] (581).");
      check("someone else's kill ignored", c.kills.size(), 3);
      t2.onMessage("[] Kricostro died.", n += 40_000);
      check("own death without killer", c.death.category() + "/" + c.death.detail() + " killer=" + c.death.killer(), "OTHER/unknown killer=null");
      t2.onMessage("[] Kricostro, you were eliminated. (Score: 8)", n += 1000);
      check("death line kept (not replaced by summary)", c.death.raw(), "Kricostro died.");
      // Eliminated with no recognisable death line: still a death
      t2.onMessage(" Sky Battle\n x", n += 60_000); t2.onMessage("[] Game Started!", n += 1000);
      t2.onMessage("[] Kricostro was turned into a newt somehow.", n += 40_000);
      t2.onMessage("[] Kricostro, you were eliminated. (Score: 3)", n += 1000);
      check("eliminated without a death line -> death (other)", t2.current().death.category() + " deathCounts=" + t2.current().deathCounts(), "OTHER deathCounts=true");
    }
    // --- Mini Sky Battle by player count: the sidebar shows "PLAYERS REMAINING: x/16" (regular games: x/32)
    {
      check("parse 24/32", ChatParser.sidebarPlayerTotal("PLAYERS REMAINING: 24/32"), 32);
      check("parse with glyphs/spaces", ChatParser.sidebarPlayerTotal("\uE001 Players Remaining:  9 / 16"), 16);
      check("parse unrelated line", ChatParser.sidebarPlayerTotal("MAP: Frostbite") + " " + ChatParser.sidebarPlayerTotal("GAME 1/1"), "0 0");
      check("Public -> Plobby -> Mini -> Public", Lobby.PUBLIC.next() + " " + Lobby.PUBLIC.next().next() + " " + Lobby.MINI.next(), "PLOBBY MINI PUBLIC");
      SessionStats s3 = new SessionStats(); PartyState p3 = new PartyState(); List<GameRecord> d3 = new ArrayList<>();
      GameTracker t3 = new GameTracker(s3, p3, d3::add); t3.setSelf("Kricostro");
      long n = 9_000_000;
      // 1) Mini: banner and title are plain "Sky Battle", only the 16 gives it away -> saved as Mini
      t3.onSidebar("MCCI: SKY BATTLE", List.of("MAP: Frostbite"), n);
      t3.onMessage(" Sky Battle\n x", n += 1000); t3.onMessage("[] Game Started!", n += 1000);
      check("before the sidebar is read: public", t3.current().lobby(), "PUBLIC");
      t3.onSidebar("MCCI: SKY BATTLE", List.of("MAP: Frostbite", "PLAYERS REMAINING: 16/16", "TEAMS: 4"), n += 1000);
      t3.onMessage("[] Bob was slain by Kricostro.", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 15/16"), n += 1000);
      check("mini by count: lobby", t3.current().lobby() + " ignored=" + t3.current().ignored(), "MINI ignored=false");
      check("mini by count: live kill in Mini only", s3.view(Lobby.MINI, t3.current(), n).kills + " public=" + s3.view(false, t3.current(), n).kills, "1 public=0");
      t3.onMessage("[] Red Team wins the game!", n += 120_000);
      t3.onMessage("[] Kricostro, you survived the battle! (Score: 900)", n += 500);
      t3.tick(n += 5000);
      check("mini by count: saved as Mini", d3.size() + " " + d3.get(0).lobby() + " mini games=" + s3.view(Lobby.MINI, null, n).games + " wins=" + s3.view(Lobby.MINI, null, n).wins + " public games=" + s3.view(false, null, n).games, "1 MINI mini games=1 wins=1 public games=0");
      // 2) Regular game: 32 -> public
      t3.onMessage(" Sky Battle\n x", n += 30_000); t3.onMessage("[] Game Started!", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 32/32"), n += 1000);
      t3.onMessage("[] Bob was slain by Kricostro.", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 20/32"), n += 60_000);
      t3.onMessage("[] Red Team wins the game!", n += 60_000); t3.tick(n += 5000);
      check("regular (x/32): public", d3.size() + " " + d3.get(1).lobby() + " maxPlayers=" + d3.get(1).maxPlayersSeen, "2 PUBLIC maxPlayers=32");
      // 3) Fuller than 16 but not full (e.g. 27) -> public
      t3.onMessage(" Sky Battle\n x", n += 30_000); t3.onMessage("[] Game Started!", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 27/27"), n += 1000);
      t3.onMessage("[] Red Team wins the game!", n += 120_000); t3.tick(n += 5000);
      check("x/27: public", d3.size() + " " + d3.get(2).lobby(), "3 PUBLIC");
      // 4) A glitchy low total once, but 32 seen too -> still public
      t3.onMessage(" Sky Battle\n x", n += 30_000); t3.onMessage("[] Game Started!", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 0/0"), n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 12/16"), n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 30/32"), n += 1000);
      t3.onMessage("[] Red Team wins the game!", n += 120_000); t3.tick(n += 5000);
      check("one odd x/16 reading in a 32 game: public", d3.size() + " " + d3.get(3).lobby(), "4 PUBLIC");
      // 5) No player-count line at all (sidebar changed) -> public, as before
      t3.onMessage(" Sky Battle\n x", n += 30_000); t3.onMessage("[] Game Started!", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("MAP: Frostbite"), n += 1000);
      t3.onMessage("[] Red Team wins the game!", n += 120_000); t3.tick(n += 5000);
      check("no count line: public", d3.size() + " " + d3.get(4).lobby(), "5 PUBLIC");
      // 6) Plobby with 12 players -> plobby, not mini
      t3.onSidebar("MCCI: SKY BATTLE (Plobby)", List.of(), n += 30_000);
      t3.onMessage(" Sky Battle\n x", n += 1000); t3.onMessage("[] Game Started!", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE (Plobby)", List.of("PLAYERS REMAINING: 12/12"), n += 1000);
      t3.onMessage("[] Red Team wins the game!", n += 120_000); t3.tick(n += 5000);
      check("plobby x/12: plobby", d3.size() + " " + d3.get(5).lobby(), "6 PLOBBY");
      // 7) Mini where you die and leave: a Mini death, not a public one
      t3.onSidebar("MCCI: SKY BATTLE", List.of(), n += 30_000);
      t3.onMessage(" Sky Battle\n x", n += 1000); t3.onMessage("[] Game Started!", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 16/16"), n += 1000);
      t3.onMessage("[] Kricostro was slain by Bob.", n += 60_000);
      t3.onWorldChanged(n += 2000);
      check("mini, died and left: Mini death", d3.size() + " mini deaths=" + s3.view(Lobby.MINI, null, n).deaths + " public deaths=" + s3.view(false, null, n).deaths, "7 mini deaths=1 public deaths=0");
      // 8) Mini in the first 30 seconds: the same 30-second rule as public games
      t3.onMessage(" Sky Battle\n x", n += 30_000); t3.onMessage("[] Game Started!", n += 1000);
      t3.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 16/16"), n += 1000);
      t3.onMessage("[] Kricostro was slain by Bob.", n += 10_000);
      check("mini early death doesn't count", t3.current().lobby() + " deathCounts=" + t3.current().deathCounts(), "MINI deathCounts=false");
      t3.onWorldChanged(n += 2000);
    }
    // --- Mini Sky Battle from chat alone (mod 1.8.5): same banner and sidebar as regular games, but chat announces
    //     deaths, eliminated teams and "N players remain!". Wording from real games.
    {
      String[] eight = {"Red", "Blue", "Green", "Yellow", "Aqua", "Pink", "Lime", "Orange"};
      Sim m = new Sim();
      m.start(); m.kill("Bob"); m.deaths(5); m.chat("[] 10 players remain!");
      check("chat mini: 6 deaths then 10 remain = 16 players", m.t.current().lobby() + " " + m.t.current().sizeInfo().split(" ")[0], "MINI players=16");
      check("chat mini: live kill in Mini, not Public", m.s.view(Lobby.MINI, m.t.current(), m.n).kills + " public=" + m.s.view(false, m.t.current(), m.n).kills, "1 public=0");
      m.chat("[] Red Team was eliminated.", "[] Lime Team was eliminated.", "[] Only 5 players remain!", "[] Pink Team was eliminated.", "Aqua Team wins the game!",
          "Kricostro, you survived the battle! (Score: 312)", "Outlived 15 player(s).", "Aqua Team, you finished 1st! (Score: 990)", "Outlived 3 team(s).");
      check("chat mini: win saved as Mini", m.done.size() + " " + m.last().lobby() + " wins=" + m.s.view(Lobby.MINI, null, m.n).wins + " public games=" + m.s.view(false, null, m.n).games, "1 MINI wins=1 public games=0");
      check("chat mini: json", m.last().toJson("t").contains("\"mini\":true"), true);

      m = new Sim(); m.chat(" Sky Battle\n x", "[] Ann died."); m.chat("[] Game Started!"); m.deaths(5); m.chat("10 players remain!");
      check("a death while waiting counts too", m.t.current().sizeInfo().split(" ")[0] + " " + m.t.current().lobby(), "players=16 MINI");

      m = new Sim(); m.start(); m.deaths(2); m.chat("[] 30 players remain!");
      check("chat regular: 30 remain", m.t.current().lobby() + " " + m.t.current().sizeInfo().split(" ")[0], "PUBLIC players=32");
      m = new Sim(); m.start(); m.deaths(2); m.chat("20 players remain!");
      check("chat regular: 22 players", m.t.current().lobby(), "PUBLIC");
      m = new Sim(); m.start(); m.deaths(4); m.chat("10 players remain!");
      for (int i = 0; i < 5; i++) m.chat("[] " + eight[i] + " Team was eliminated.");
      check("quiet regular game (14 players, 5+ teams): public", m.t.current().lobby(), "PUBLIC");
      m = new Sim(); m.start(); m.chat("[] Kricostro was slain by Bob.", "Kricostro, you were eliminated. (Score: 10)", "Outlived 20 player(s).", "Red Team, you were eliminated. (Score: 99)", "Outlived 5 team(s).");
      check("outlived 5 teams: public", m.last().lobby(), "PUBLIC");
      m = new Sim(); m.start(); m.chat("Red Team, you finished 1st! (Score: 99)", "Outlived 2 team(s).");
      check("1st, outlived 2 teams: mini (one team never showed up)", m.last().lobby(), "MINI");
      m = new Sim(); m.start(); m.chat("Red Team, you finished 1st! (Score: 99)", "Outlived 6 team(s).");
      check("1st, outlived 6 teams: public", m.last().lobby(), "PUBLIC");
      m = new Sim(); m.chat("[Plobby] Bob: hi"); m.start(); m.t.onSidebar("MCCI: SKY BATTLE (Plobby)", List.of(), m.n); m.deaths(6); m.chat("10 players remain!");
      check("16-player plobby stays a plobby", m.t.current().lobby(), "PLOBBY");

      // Died and left before chat gave anything away
      m = new Sim(); m.start(); m.n += 40_000; m.leave();
      check("nothing known: public", m.last().lobby(), "PUBLIC");
      m = new Sim(); m.start(); m.deaths(6); m.chat("10 players remain!"); m.leave(); m.start(); m.n += 40_000; m.leave();
      check("nothing known, right after a Mini: Mini", m.last().lobby(), "MINI");
      m = new Sim(); m.start(); m.deaths(6); m.chat("10 players remain!"); m.leave(); m.n += 30 * 60_000; m.start(); m.n += 40_000; m.leave();
      check("nothing known, half an hour after a Mini: public", m.last().lobby(), "PUBLIC");
      m = new Sim(); m.start(); m.t.onPlayersInTab(32, m.n); m.deaths(2); m.chat("30 players remain!"); m.leave(); m.start(); m.t.onPlayersInTab(16, m.n); m.n += 40_000; m.leave();
      check("tab list was right before, now shows 16: Mini", m.last().lobby(), "MINI");
      m = new Sim(); m.start(); m.t.onPlayersInTab(12, m.n); m.deaths(2); m.chat("30 players remain!"); m.leave(); m.start(); m.t.onPlayersInTab(12, m.n); m.n += 40_000; m.leave();
      check("tab list was wrong before: not trusted", m.last().lobby(), "PUBLIC");
      m = new Sim(); m.start(); m.n += 40_000; m.leave(); m.s.serverSaysMini(m.last().clientGameId.toString(), true);
      check("the backend's answer is followed", m.last().lobby() + " " + m.s.view(Lobby.MINI, null, m.n).games, "MINI 1");
    }
    // --- kill types seen as "Unknown" before 1.8.5
    {
      Sim m = new Sim(); m.start();
      m.chat("[] Bob tried to swim in lava to escape Kricostro. [+52]", "[] Ann was hooked to death by Kricostro.", "[] Kricostro tried to swim in lava.");
      check("lava and hook kills", m.t.current().kills.get(0).detail() + " " + m.t.current().kills.get(1).detail() + " death=" + m.t.current().death.detail(), "lava hook death=lava");
      check("their names", KillCategory.howLabel("other", "lava") + " / " + KillCategory.howLabel("other", "hook"), "Lava / Hooked");
    }
    // --- dead, then left before the summary: spectating isn't play time, and it isn't "left early"
    {
      Sim m = new Sim(); m.start(); m.n += 59_000; m.chat("[] Kricostro was slain by Bob."); m.n += 100_000; m.leave();
      check("play time ends at the death", m.last().playMillis() / 1000 + " left=" + m.last().leftEarly, "60 left=false");
    }
    // --- menu animations: same speed at any frame rate, always end exactly on the target
    {
      float[] at = new float[2];
      for (int run = 0; run < 2; run++) {
        Anim an = new Anim(1); int fps = run == 0 ? 40 : 400; long ns = 1_000_000_000L; an.frame(ns);
        for (int f = 0; f < fps / 10; f++) { ns += 1_000_000_000L / fps; an.frame(ns); at[run] = an.glide(0, 1f); }
      }
      check("glide: same at 40 and 400 fps", Math.abs(at[0] - at[1]) < 0.01 && at[0] > 0.8, true);
      Anim an = new Anim(2); long ns = 1; for (int f = 0; f < 60; f++) { an.frame(ns += 16_000_000); an.glide(0, 0.5f); }
      check("glide: ends on the target, others untouched", an.glide(0, 0.5f) + " " + an.glide(1, 0f), "0.5 0.0");
      an.reset(0, 1); an.frame(ns += 60_000_000_000L);
      check("a long pause doesn't jump", an.glide(0, 1f) < 0.7f, true);
      check("one-off effect", Anim.progress(0, 5, 100) + " " + Anim.progress(1_000_000, 1_000_000, 100) + " " + Anim.progress(1_000_000, 101_000_000, 100) + " " + (Anim.progress(1, 50_000_001, 100) > 0.8), "1.0 0.0 1.0 true");
      check("colours", String.format("%08X %08X %08X %08X", Anim.mix(0xFF000000, 0xFFFFFFFF, 0.5f), Anim.mix(0x1FFFFFFF, 0x38FFFFFF, 1f), Anim.fade(0xF21A1528, 0f), Anim.fade(0xF21A1528, 1f)), "FF808080 38FFFFFF 001A1528 F21A1528");
    }

    System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
  }
}
