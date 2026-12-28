import net.skybattlestats.core.*;

import java.util.*;

/** Party and teammate checks (mod 1.8.5). Run: java PartyTests (with the mod's classes on the class path). */
public class PartyTests {
	static int failed, passed;
	static final String ME = "Kricostro";
	static final String INTRO = " \n Sky Battle\n Fight with your team to survive and be the last team standing!";

	static void check(String name, boolean ok, Object detail) {
		if (ok) passed++; else failed++;
		System.out.println((ok ? "PASS " : "FAIL ") + name + " -> " + detail);
	}

	static final class Run {
		final PartyState party = new PartyState();
		final List<GameRecord> done = new ArrayList<>();
		final GameTracker t = new GameTracker(new SessionStats(), party, done::add);
		long now = 1_800_000_000_000L;

		Run() {
			t.setSelf(ME);
		}

		Run chat(String... lines) {
			for (String l : lines) {
				now += 1000;
				t.tick(now);
				t.onMessage(l, now);
			}
			return this;
		}

		Run startGame() {
			chat(INTRO, "Game Started!");
			t.onSidebar("MCCI: SKY BATTLE", List.of("PLAYERS REMAINING: 32/32"), now);
			return this;
		}

		Run endGame() {
			now += 60_000;
			chat("Yellow Team, you finished 3rd! (Score: 430)", "Outlived 5 team(s).");
			return this;
		}

		GameRecord last() {
			return done.get(done.size() - 1);
		}
	}

	public static void main(String[] a) {
		// 1. a party made before the game
		Run r = new Run().chat("buddy00 has been invited to your party.", "buddy00 has joined the party.").startGame().endGame();
		check("party made before the game", r.last().inParty && r.last().partyMembers.equals(List.of("buddy00")) && !r.last().partyJoinedDuringGame,
				r.last().inParty + " " + r.last().partyMembers);

		// 2. someone joins mid-game: not credited to this game, credited to the next
		r.startGame().chat("TheFriendator44 has been invited to your party.", "TheFriendator44 has joined the party.").endGame();
		check("joined mid-game isn't in that game", r.last().partyMembers.equals(List.of("buddy00")), r.last().partyMembers);
		r.startGame().endGame();
		check("...but is in the next one", r.last().partyMembers.equals(List.of("buddy00", "TheFriendator44")), r.last().partyMembers);

		// 3. you join a party mid-game: that game isn't a party game, and says so (no party from the API either)
		r = new Run().startGame().chat("SnowmanRabbit invites you to their party!>", "You have joined the party.").endGame();
		check("party made mid-game", !r.last().inParty && r.last().partyJoinedDuringGame, r.last().inParty + " joinedDuring=" + r.last().partyJoinedDuringGame);
		check("json says joined during game", r.last().toJson("t").contains("\"partyJoinedDuringGame\":true"), "");
		r.startGame().endGame();
		check("next game: party with the leader", r.last().inParty && r.last().partyMembers.equals(List.of("SnowmanRabbit")) && !r.last().partyJoinedDuringGame,
				r.last().partyMembers);

		// 4. leaving
		r.chat("You left the party.").startGame().endGame();
		check("You left the party.", !r.last().inParty && r.last().partyMembers.isEmpty(), r.last().inParty);
		r = new Run().chat("SnowmanRabbit invites you to their party!>", "You have joined the party.",
				"You left the party.", "You left the queue because you left the party you were in.").startGame().endGame();
		check("left (queue message too)", !r.last().inParty, r.last().inParty);
		r = new Run().chat("You have joined the party.", "Your party has been disbanded.", "SnowmanRabbit leaves the party.").startGame().endGame();
		check("disbanded", !r.last().inParty, r.last().inParty);
		r = new Run().chat("You have joined the party.", "You are not in a party.").startGame().endGame();
		check("You are not in a party.", !r.last().inParty, r.last().inParty);
		r = new Run().chat("You have joined the party.", "You left the party. [x2]").startGame().endGame();
		check("repeat counter [x2] ignored", !r.last().inParty, r.last().inParty);

		// 5. your own party: the last one leaving means you're alone
		r = new Run().chat("Bwaymo has been invited to your party.", "Bwaymo has joined the party.", "Bwaymo leaves the party.").startGame().endGame();
		check("own party, last member left", !r.last().inParty, r.last().inParty);
		r = new Run().chat("Bwaymo has joined the party.", "Friend0x has joined the party.", "Bwaymo has been removed from the party.").startGame().endGame();
		check("own party, one of two removed", r.last().inParty && r.last().partyMembers.equals(List.of("Friend0x")), r.last().partyMembers);

		// 6. someone else's party: others may be in it unannounced, so a leaver doesn't end it
		r = new Run().chat("onlypal invites you to their party!>", "You have joined the party.", "onlypal leaves the party.").startGame().endGame();
		check("their party, leader left", r.last().inParty && r.last().partyMembers.isEmpty(), r.last().inParty + " " + r.last().partyMembers);

		// 7. after a restart the mod knows nothing; party chat during a game shows the party already existed
		r = new Run().startGame().chat("[Party] Sky_Battle: ur disguised.").endGame();
		check("party chat mid-game (after restart)", r.last().inParty && r.last().partyMembers.equals(List.of("Sky_Battle")) && !r.last().partyJoinedDuringGame,
				r.last().inParty + " " + r.last().partyMembers);
		r = new Run().chat("Your party is not ready to re-queue.").startGame().endGame();
		check("re-queue message", r.last().inParty, r.last().inParty);
		r = new Run().chat("Teleporting you to be with your fellow party members...").startGame().endGame();
		check("teleport to party", r.last().inParty, r.last().inParty);
		r = new Run().chat("You are now in the Party chat.").startGame().endGame();
		check("party chat channel", r.last().inParty, r.last().inParty);
		r = new Run().chat("[Party] Kricostro: hi").startGame().endGame();
		check("own party chat line", r.last().inParty && r.last().partyMembers.isEmpty(), r.last().partyMembers);
		r = new Run().chat("[Party] Sky_Battle:").startGame().endGame();
		check("empty party chat message (emoji only)", r.last().inParty, r.last().inParty);
		r = new Run().chat("ThirdPal_ has been promoted to party leader.").startGame().endGame();
		check("promoted to leader", r.last().inParty && r.last().partyMembers.equals(List.of("ThirdPal_")), r.last().partyMembers);

		// 8. offline leader
		r = new Run().chat("SnowmanRabbit invites you to their party!>", "You have joined the party.",
				"SnowmanRabbit has gone offline, making you the new party leader.").startGame().endGame();
		check("leader went offline", r.last().inParty && r.last().partyMembers.isEmpty(), r.last().inParty + " " + r.last().partyMembers);

		// 9. not party messages
		r = new Run().chat("Kricostro: he is the partymaster btw", "Whumsicle: party up", "Buddy_Nk can't receive party invites because they are in a game.",
				"Bwaymo is already in a party.", "Friend0x has been invited to your party.").startGame().endGame();
		check("chat about parties isn't a party", !r.last().inParty, r.last().inParty);
		r = new Run().chat("You have joined the party.").chat("Kricostro has joined the party.").startGame().endGame();
		check("your own name joining = you", r.last().inParty && r.last().partyMembers.isEmpty(), r.last().partyMembers);

		// 10. kept across a restart for 5 minutes
		PartyState p = new PartyState();
		p.setSelf(ME);
		p.onLine("buddy00 has joined the party.", 1000);
		p.onLine("bobme has joined the party.", 2000);
		Properties saved = p.save(10_000);
		PartyState q = new PartyState();
		q.setSelf(ME);
		check("restored within 5 min", q.load(saved, 10_000 + 4 * 60_000, 5 * 60_000) && q.inParty() && q.members().equals(List.of("buddy00", "bobme")), q.members());
		check("members keep their join times", q.membersBefore(1500).equals(List.of("buddy00")), q.membersBefore(1500));
		PartyState old = new PartyState();
		check("not restored after 6 min", !old.load(saved, 10_000 + 6 * 60_000, 5 * 60_000) && !old.inParty(), old.inParty());
		Properties broken = new Properties();
		broken.setProperty("savedAt", "nope");
		check("broken file ignored", !new PartyState().load(broken, 10_000, 5 * 60_000), "");
		p.onLine("You left the party.", 20_000);
		check("not in a party isn't restored", !new PartyState().load(p.save(20_000), 20_000, 5 * 60_000), "");

		// 11. teammates
		r = new Run().startGame();
		r.t.onTeammates(List.of("Friend0x", "Bwaymo", "Kricostro"), r.now);
		r.t.onTeammates(List.of("friend0x", "Second_Pal"), r.now + 2000);
		r.t.onTeammates(List.of("a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8"), r.now + 4000); // not a team
		r.endGame();
		check("teammates collected (no self, no dupes, no big lists)", r.last().teammates.equals(List.of("Friend0x", "Bwaymo", "Second_Pal")), r.last().teammates);
		check("json has teammates", r.last().toJson("t").contains("\"teammates\":[\"Friend0x\",\"Bwaymo\",\"Second_Pal\"]"), "");
		r.startGame().chat("Kricostro was slain by Bwaymo.");
		r.t.onTeammates(List.of("Spectator1"), r.now);
		r.endGame();
		check("no teammates after you died", r.last().teammates.isEmpty(), r.last().teammates);
		r = new Run().chat("[Plobby] nSample: hi", "buddy00 has joined the party.").startGame();
		r.t.onSidebar("MCCI: SKY BATTLE (Plobby)", List.of(), r.now);
		r.t.onTeammates(List.of("buddy00"), r.now);
		r.endGame();
		String pj = r.last().toJson("t");
		check("plobby: no party, no teammates sent", r.last().plobby() && pj.contains("\"inParty\":false") && pj.contains("\"teammates\":[]")
				&& pj.contains("\"partyMembers\":[]"), pj.substring(pj.indexOf("\"inParty\"")));

		// 12. party chat is player chat: Minecraft hands it over separately from the server's own messages (mod 1.8.5)
		r = new Run().startGame();
		r.t.onPlayerChat("[Party] \uE2FA\uE26C\uE083\uE002PartyPal\uE2F6: hey", r.now);
		r.endGame();
		check("party chat (player chat) shows the party", r.last().inParty && r.last().partyMembers.equals(List.of("PartyPal")), r.last().partyMembers);
		r = new Run().startGame();
		r.t.onPlayerChat("PartyPal: You have joined the party.", r.now);
		r.t.onPlayerChat("You have joined the party.", r.now);
		r.t.onPlayerChat("Hello\n[Party] PartyPal: hi", r.now);
		r.t.onPlayerChat("Bob was slain by Kricostro.", r.now);
		r.endGame();
		check("other player chat can't fake a party or a kill", !r.last().inParty && r.last().kills.isEmpty(), r.last().inParty + " " + r.last().kills);

		// 13. every game is a server change ("join"): only being away from MCC Island for 5 minutes ends the party
		PartyState h = new PartyState();
		h.setSelf(ME);
		long T0 = 1_000_000, MIN = 60_000, FORGET = 5 * MIN;
		h.onIslandJoin(T0, FORGET);
		h.onIslandLeave(T0 + MIN);
		h.onIslandJoin(T0 + 20 * MIN, FORGET); // back after another server
		h.onLine("buddy00 has joined the party.", T0 + 21 * MIN);
		h.onIslandJoin(T0 + 22 * MIN, FORGET); // to a game
		h.onIslandJoin(T0 + 30 * MIN, FORGET); // to the next one
		check("server changes keep the party", h.inParty() && h.members().equals(List.of("buddy00")), h.members());
		h.onIslandLeave(T0 + 31 * MIN);
		h.onIslandJoin(T0 + 33 * MIN, FORGET);
		check("back within 5 minutes: party kept", h.inParty(), h.inParty());
		h.onIslandLeave(T0 + 34 * MIN);
		h.onIslandJoin(T0 + 40 * MIN, FORGET);
		check("away for 6 minutes: party forgotten", !h.inParty(), h.inParty());
		h.load(saved, 10_000 + MIN, FORGET);
		h.onIslandJoin(10_000 + 2 * MIN, FORGET);
		h.onIslandJoin(10_000 + 20 * MIN, FORGET);
		check("party from before a restart survives server changes", h.inParty() && h.members().size() == 2, h.members());

		// 14. a member who drops out and comes back
		r = new Run().chat("buddy00 has joined the party.", "buddy00 has gone offline, making you the new party leader.").startGame().endGame();
		check("only member offline: still a party, without them", r.last().inParty && r.last().partyMembers.isEmpty(), r.last().partyMembers);
		r.chat("buddy00 has come online!").startGame().endGame();
		check("back online: in the party again", r.last().inParty && r.last().partyMembers.equals(List.of("buddy00")), r.last().partyMembers);
		r.chat("buddy00 has gone offline, making you the new party leader.", "buddy00 has been removed from the party.").startGame().endGame();
		check("offline member removed: party over", !r.last().inParty, r.last().inParty);
		r = new Run().chat("buddy00 has come online!").startGame().endGame();
		check("a friend coming online isn't a party", !r.last().inParty, r.last().inParty);

		// 15. MCC Island's own answer (through the backend) corrects the mod
		PartyState w = new PartyState();
		w.setSelf(ME);
		w.onLine("onlypal invites you to their party!>", 1000);
		w.onLine("You have joined the party.", 2000);
		w.serverSays(false, List.of(), 1500, 3000);
		check("answer older than chat is ignored", w.inParty(), w.inParty());
		w.serverSays(true, List.of("onlypal", "Bwaymo", ME), 5000, 6000);
		check("answer adds members", w.members().equals(List.of("onlypal", "Bwaymo")), w.members());
		w.serverSays(true, List.of("Bwaymo"), 7000, 8000);
		check("answer drops who left", w.members().equals(List.of("Bwaymo")), w.members());
		w.serverSays(false, List.of(), 9000, 10_000);
		check("no party any more", !w.inParty() && w.members().isEmpty(), w.inParty());
		w.serverSays(true, List.of("Bwaymo"), 11_000, 12_000);
		check("a party the mod missed", w.inParty() && w.formedAt() == 0 && w.members().equals(List.of("Bwaymo")), w.members());

		// 16. a party that ends during the game was still there when it started
		r = new Run().chat("buddy00 has joined the party.").startGame().chat("You left the party.").endGame();
		check("left mid-game: still a party game, and says so", r.last().inParty && r.last().partyLeftDuringGame
				&& r.last().toJson("t").contains("\"partyLeftDuringGame\":true"), r.last().inParty + " " + r.last().partyLeftDuringGame);

		// 17. queue messages that only come in a party
		for (String msg : List.of("You have sent a teleport request to all party members.", "You left the queue because a party member left the network.",
				"You left the queue because your party leader changed.", "You left the queue because a new player joined your party.")) {
			r = new Run().chat(msg).startGame().endGame();
			check(msg, r.last().inParty, r.last().inParty);
		}

		System.out.println(failed == 0 ? "ALL PASSED (" + passed + ")" : failed + " FAILED, " + passed + " passed");
		if (failed > 0) System.exit(1);
	}
}
