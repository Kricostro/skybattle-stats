package net.skybattlestats;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.skybattlestats.core.GameTracker;
import net.skybattlestats.core.PartyState;
import net.skybattlestats.core.SessionStats;
import net.skybattlestats.net.ApiClient;
import net.skybattlestats.ui.StatsScreen;
import net.skybattlestats.update.UpdateUi;
import net.skybattlestats.update.Updater;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

public final class SkyBattleStatsClient implements ClientModInitializer {
	public static final String MOD_ID = "skybattlestats";
	private static final Logger LOG = LoggerFactory.getLogger("SkyBattleStats");
	private static final long PARTY_FORGET_AFTER_MS = 5 * 60_000; // party info is stale after this long offline
	private static final long PARTY_SAVE_EVERY_MS = 30_000; // while in a party, so a crash or restart can pick it up
	private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

	private static SkyBattleStatsClient instance;

	private final SessionStats session = new SessionStats();
	private final PartyState party = new PartyState();
	private Settings settings;
	private ApiClient api;
	private GameTracker tracker;
	private Updater updater;
	private UpdateUi updateUi;
	private KeyMapping openMenuKey;

	private boolean onIsland;
	private Path partyFile;
	private long partySavedChange = -1;
	private long partySavedAt;
	private Object lastLevel;
	private int tickCounter;
	private StatsScreen pendingScreen; // opened next tick (after the chat screen from /skb has closed)
	private long lastTickErrorAt;

	public static SkyBattleStatsClient get() { return instance; }
	public static Settings settings() { return instance.settings; }
	public SessionStats session() { return session; }
	public PartyState party() { return party; }
	public GameTracker tracker() { return tracker; }
	public ApiClient api() { return api; }
	public Updater updater() { return updater; }
	public boolean onIsland() { return onIsland; }

	@Override
	public void onInitializeClient() {
		instance = this;
		Path dir = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
		String version = FabricLoader.getInstance().getModContainer(MOD_ID)
				.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("dev");
		settings = Settings.load(dir);
		api = new ApiClient(dir, version);
		tracker = new GameTracker(session, party, game -> {
			if (game.plobby()) LOG.info("Game finished: Plobby");
			else LOG.info("Game finished: {} party={} members={} teammates={} {}", game.lobby().label, game.inParty,
					game.partyMembers, game.teammates, game.sizeInfo());
			api.submit(game);
		});
		// The backend asks MCC Island about the party and the kind of game: this session's numbers follow its answer,
		// and so does the party the mod thinks you're in.
		api.setOnUploaded((id, answer, askedAt) -> {
			Boolean inParty = bool(answer, "inParty");
			if (inParty != null) session.serverSaysParty(id, inParty, names(answer, "partyMembers"));
			Boolean mini = bool(answer, "mini");
			if (mini != null) session.serverSaysMini(id, mini);
			Boolean partyNow = bool(answer, "partyNow");
			if (partyNow != null) party.serverSays(partyNow, names(answer, "partyNowMembers"), askedAt, System.currentTimeMillis());
		});
		partyFile = dir.resolve("party.properties");
		loadParty();

		// In-game updates from GitHub (see Updater): check at launch, install the downloaded jar when the game closes.
		String mcVersion = FabricLoader.getInstance().getModContainer("minecraft")
				.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("1.21.11");
		Path ownJar = findOwnJar();
		updater = new Updater(dir, Updater.GITHUB_API, Updater.GITHUB_DOWNLOADS, version, mcVersion, ownJar);
		updateUi = new UpdateUi(updater);
		if (updater.state() == Updater.State.DISABLED) {
			LOG.info("Auto-update is off: {}", updater.disabledReason());
		} else {
			LOG.info("Auto-update is on (mod file: {})", ownJar);
		}
		ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
			if (settings.checkForUpdates) updater.checkForUpdates(false);
		});
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			if (onIsland) saveParty(System.currentTimeMillis());
			updater.installOnExit();
		});
		Runtime.getRuntime().addShutdownHook(new Thread(updater::installOnExit, "SkyBattleStats-update-install"));

		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
		openMenuKey = KeyBindingHelper.registerKeyBinding(
				new KeyMapping("key.skybattlestats.open_menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, category));

		// Every handler below catches its own errors: a bug in the mod must never crash or kick the player.
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
			try {
				onJoin(client);
			} catch (Throwable t) {
				LOG.error("Failed to handle joining a server", t);
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			try {
				onLeave();
			} catch (Throwable t) {
				LOG.error("Failed to handle leaving a server", t);
			}
		});

		// The game's own messages, and what players write (only party and plobby chat is used). Also messages another
		// mod hides from the chat window (the "canceled" events): they still say what's going on.
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> readChat(message, overlay, false));
		ClientReceiveMessageEvents.GAME_CANCELED.register((message, overlay) -> readChat(message, overlay, false));
		ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, at) -> readChat(message, false, true));
		ClientReceiveMessageEvents.CHAT_CANCELED.register((message, signed, sender, params, at) -> readChat(message, false, true));

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> {
			// /skb [player]: that player's lifetime Sky Battle stats (yours if no name is given). Suggests the
			// players in your lobby. There's no update command: updates are in the menu (J) and the chat button.
			dispatcher.register(ClientCommandManager.literal("skb")
					.executes(ctx -> lookupCommand(ctx, ctx.getSource().getClient().getUser().getName()))
					.then(ClientCommandManager.argument("player", StringArgumentType.word())
							.suggests((ctx, builder) -> suggestLobbyPlayers(builder))
							.executes(ctx -> lookupCommand(ctx, StringArgumentType.getString(ctx, "player")))));
			// What the chat [Update] button runs. Only exists after that button was shown, and only works with its code.
			dispatcher.register(ClientCommandManager.literal(UpdateUi.BUTTON_COMMAND)
					.requires(source -> updateUi.buttonShown())
					.then(ClientCommandManager.argument("code", StringArgumentType.word())
							.executes(ctx -> {
								String reply = updateUi.buttonClicked(StringArgumentType.getString(ctx, "code"));
								ctx.getSource().sendFeedback(Component.literal("[SkyBattle Stats] " + reply));
								return 1;
							})));
		});

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			try {
				onTick(client);
			} catch (Throwable t) {
				tickError(t);
			}
		});
		LOG.info("SkyBattle Stats {} loaded", version);
	}

	private void readChat(Component message, boolean overlay, boolean fromPlayer) {
		if (overlay || !onIsland) return;
		try {
			long now = System.currentTimeMillis();
			if (fromPlayer) tracker.onPlayerChat(message.getString(), now);
			else tracker.onMessage(message.getString(), now);
		} catch (Exception e) {
			LOG.error("Failed to read chat message", e);
		}
	}

	private static Boolean bool(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : null;
	}

	private static List<String> names(JsonObject o, String key) {
		List<String> out = new ArrayList<>();
		if (o.get(key) instanceof JsonArray list) {
			for (JsonElement e : list) {
				if (e.isJsonPrimitive() && PLAYER_NAME.matcher(e.getAsString()).matches()) out.add(e.getAsString());
			}
		}
		return out;
	}

	private int lookupCommand(CommandContext<FabricClientCommandSource> ctx, String name) {
		if (!name.matches("[A-Za-z0-9_]{1,16}")) {
			ctx.getSource().sendError(Component.literal("That isn't a valid Minecraft name."));
			return 0;
		}
		pendingScreen = new StatsScreen(api.lookup(name));
		return 1;
	}

	/** /skb suggestions: the players in your lobby (the tab list), without you. */
	private static CompletableFuture<Suggestions> suggestLobbyPlayers(SuggestionsBuilder builder) {
		try {
			Minecraft mc = Minecraft.getInstance();
			ClientPacketListener connection = mc.getConnection();
			if (connection != null) {
				String me = mc.getUser().getName();
				String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
				List<String> names = new ArrayList<>();
				for (PlayerInfo p : connection.getOnlinePlayers()) {
					String n = p.getProfile() == null ? null : p.getProfile().name();
					if (n != null && PLAYER_NAME.matcher(n).matches() && !n.equalsIgnoreCase(me)
							&& n.toLowerCase(Locale.ROOT).startsWith(typed)) names.add(n);
				}
				names.sort(String.CASE_INSENSITIVE_ORDER);
				for (String n : names) builder.suggest(n);
			}
		} catch (Exception e) {
			LOG.debug("Couldn't list the players in the lobby", e);
		}
		return builder.buildFuture();
	}

	/** A party saved less than 5 minutes ago (Minecraft was restarted or crashed): MCC Island still has you in it. */
	private void loadParty() {
		try {
			if (!Files.isRegularFile(partyFile)) return;
			Properties p = new Properties();
			try (InputStream in = Files.newInputStream(partyFile)) {
				p.load(in);
			}
			long now = System.currentTimeMillis();
			if (party.load(p, now, PARTY_FORGET_AFTER_MS)) LOG.info("Still in a party from before the restart: {}", party.members());
		} catch (Exception e) {
			LOG.debug("Couldn't read the saved party", e);
		}
	}

	private void saveParty(long now) {
		try {
			Path tmp = partyFile.resolveSibling("party.properties.tmp");
			Files.createDirectories(partyFile.getParent());
			try (OutputStream out = Files.newOutputStream(tmp)) {
				party.save(now).store(out, "SkyBattle Stats: your MCC Island party, kept across a quick restart");
			}
			try {
				Files.move(tmp, partyFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, partyFile, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (Exception e) {
			LOG.debug("Couldn't save the party", e);
		}
		partySavedChange = party.lastChangeAt();
		partySavedAt = now;
	}

	/** The sidebar's lines as shown on screen (MCC Island puts the text in each line's team prefix and suffix). */
	private static List<String> sidebarLines(Scoreboard board, Objective objective) {
		List<String> lines = new ArrayList<>();
		if (objective == null) return lines;
		for (ScoreHolder holder : board.getTrackedPlayers()) {
			if (!board.listPlayerScores(holder).containsKey(objective)) continue;
			PlayerTeam team = board.getPlayersTeam(holder.getScoreboardName());
			String line = team == null ? holder.getScoreboardName()
					: team.getPlayerPrefix().getString() + team.getPlayerSuffix().getString();
			line = line.replaceAll("§.", "").trim();
			if (!line.isEmpty()) lines.add(line);
		}
		Collections.reverse(lines);
		return lines;
	}

	/** The jar this mod was loaded from, or null (e.g. when running from a dev environment). */
	private static Path findOwnJar() {
		try {
			ModContainer c = FabricLoader.getInstance().getModContainer(MOD_ID).orElse(null);
			if (c != null && c.getOrigin().getKind() == ModOrigin.Kind.PATH) {
				for (Path p : c.getOrigin().getPaths()) {
					if (isJar(p)) return p.toAbsolutePath();
				}
			}
		} catch (Throwable t) {
			LOG.debug("Fabric didn't say where the mod file is", t);
		}
		try {
			Path p = Path.of(SkyBattleStatsClient.class.getProtectionDomain().getCodeSource().getLocation().toURI());
			if (isJar(p)) return p.toAbsolutePath();
		} catch (Throwable t) {
			LOG.debug("Couldn't find the mod file", t);
		}
		return null;
	}

	private static boolean isJar(Path p) {
		return p != null && Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
	}

	private void onJoin(Minecraft client) {
		ServerData server = client.getCurrentServer();
		boolean island = server != null && server.ip != null && server.ip.toLowerCase(Locale.ROOT).contains("mccisland");
		long now = System.currentTimeMillis();
		if (!island) {
			if (onIsland) onLeave();
			return;
		}
		party.onIslandJoin(now, PARTY_FORGET_AFTER_MS); // this runs at every server change too (each game)
		onIsland = true;
		session.onIslandJoin(now);
		tracker.setSelf(client.getUser().getName());
		api.ensureLinked(client);
	}

	private void onLeave() {
		if (!onIsland) return;
		long now = System.currentTimeMillis();
		tracker.onDisconnect(now);
		saveParty(now);
		session.onIslandLeave(now);
		onIsland = false;
		party.onIslandLeave(now);
		lastLevel = null;
	}

	/** Logged at most once a minute, so a repeating problem can't flood the log. */
	private void tickError(Throwable t) {
		long now = System.currentTimeMillis();
		if (now - lastTickErrorAt > 60_000) {
			lastTickErrorAt = now;
			LOG.error("SkyBattle Stats tick failed", t);
		}
	}

	private void onTick(Minecraft client) {
		long now = System.currentTimeMillis();
		while (openMenuKey.consumeClick()) {
			if (client.player != null) client.setScreen(new StatsScreen());
		}
		if (pendingScreen != null && client.player != null) {
			client.setScreen(pendingScreen);
			pendingScreen = null;
		}
		try {
			updateUi.tick(client);
		} catch (Exception e) {
			LOG.error("Update prompt failed", e);
		}
		if (!onIsland) return;

		// Moving to another server/world mid-game means the player left that game.
		Object level = client.level;
		if (level != lastLevel) {
			Object previous = lastLevel;
			lastLevel = level;
			try {
				if (previous != null && level != null) tracker.onWorldChanged(now);
			} catch (Throwable t) {
				tickError(t);
			}
		}
		// Once a second: the sidebar title says "MCCI: SKY BATTLE (Plobby)" in private lobbies, and during a game
		// a "PLAYERS REMAINING: x/32" line (if there is one) tells regular Sky Battle from Mini Sky Battle (x/16).
		if (++tickCounter % 20 == 0 && client.level != null) {
			try {
				Scoreboard board = client.level.getScoreboard();
				Objective sidebar = board.getDisplayObjective(DisplaySlot.SIDEBAR);
				String title = sidebar == null ? null : sidebar.getDisplayName().getString();
				tracker.onSidebar(title, tracker.inGame() ? sidebarLines(board, sidebar) : List.of(), now);
			} catch (Exception e) {
				LOG.debug("Couldn't read the sidebar", e);
			}
			// Every 2 seconds in a game: your teammates, so the backend can ask MCC Island about their parties.
			if (tickCounter % 40 == 0 && tracker.inGame()) {
				try {
					tracker.onTeammates(Teammates.find(client), now);
					tracker.onPlayersInTab(Teammates.playersInTab(client), now);
				} catch (Throwable t) {
					LOG.debug("Couldn't read the teams", t);
				}
			}
			// The party is saved when it changes, and every 30 seconds while you're in one.
			if (party.lastChangeAt() != partySavedChange || (party.inParty() && now - partySavedAt > PARTY_SAVE_EVERY_MS)) {
				saveParty(now);
			}
		}
		try {
			tracker.tick(now);
		} catch (Throwable t) {
			tickError(t); // uploads below keep going even if game tracking has a problem
		}
		// The backend said the saved login is no longer valid (e.g. it expired), or logging in failed a minute ago:
		// log in again now instead of the next time the player joins MCC Island, so finished games keep uploading.
		if (api.needsLink(now)) api.ensureLinked(client);
		api.tick(now);
	}
}
