package net.skybattlestats.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.skybattlestats.SkyBattleStatsClient;
import net.skybattlestats.core.GameRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Talks to the SkyBattle Stats backend.
 * <p>
 * Linking: the backend gives a one-time id, the game tells Mojang "I'm joining a server with this id"
 * (the same thing Minecraft does when you join any server), and the backend asks Mojang to confirm.
 * Your Minecraft login token only ever goes to Mojang, never to the backend.
 * <p>
 * Finished games are saved to disk first and then uploaded one by one, so nothing is lost if the
 * backend can't be reached.
 */
public final class ApiClient {
	public static final String BASE_URL = "https://ujwxdmqrzhphysyerpgb.supabase.co/functions/v1/skybattle-api";
	private static final Logger LOG = LoggerFactory.getLogger("SkyBattleStats");
	private static final long RETRY_MS = 60_000;
	private static final long STATS_RETRY_MS = 15_000; // after a failed stats request (the menu asks every frame)
	private static final long LINK_RETRY_MS = 60_000;
	private static final long SPACING_MS = 4_000; // don't burst uploads (MCC Island's API is rate limited)

	public enum LinkState { NOT_LINKED, LINKING, LINKED, FAILED }

	private final Path dir;
	private final String baseUrl;
	private final long spacingMs;
	private final Path pendingDir;
	private final Path authFile;
	private final String modVersion;
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "SkyBattleStats-uploader");
		t.setDaemon(true);
		return t;
	});

	private volatile LinkState linkState = LinkState.NOT_LINKED;
	private volatile String linkError = "";
	private volatile String token;
	private volatile String linkedUuid;
	private volatile String linkedName;
	private volatile long tokenExpiresAt;
	private final AtomicInteger uploadedThisSession = new AtomicInteger();
	private final AtomicInteger suspiciousThisSession = new AtomicInteger();
	private volatile String lastUploadError = "";
	/** Told the backend's answer for each uploaded game (e.g. a party it found through MCC Island). */
	private volatile UploadListener onUploaded;
	private volatile long nextAttemptAt;
	private final AtomicBoolean busy = new AtomicBoolean();

	// Daily / monthly / lifetime stats for the menu (separate thread so it never waits behind uploads).
	private final ExecutorService statsWorker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "SkyBattleStats-stats");
		t.setDaemon(true);
		return t;
	});
	private volatile RemoteStats remoteStats;
	private volatile long remoteStatsAt;
	private volatile long statsRetryAt;
	private volatile long linkFailedAt;
	private volatile String statsError = "";
	private final AtomicBoolean statsLoading = new AtomicBoolean();

	/** Gets the backend's answer for an uploaded game. {@code askedAt} = when the upload was sent. */
	public interface UploadListener {
		void uploaded(String gameId, JsonObject answer, long askedAt);
	}

	/** State of one /skb lookup, shown by the lookup screen. */
	public static final class LookupState {
		public final String requestedName;
		public volatile RemoteStats.Lookup result;
		public volatile String error = "";
		public volatile boolean loading = true;

		LookupState(String requestedName) {
			this.requestedName = requestedName;
		}
	}

	public ApiClient(Path configDir, String modVersion) {
		this(configDir, modVersion, BASE_URL, SPACING_MS);
	}

	/** For tests: another backend address and no pause between uploads. */
	ApiClient(Path configDir, String modVersion, String baseUrl, long spacingMs) {
		this.dir = configDir;
		this.baseUrl = baseUrl;
		this.spacingMs = spacingMs;
		this.pendingDir = configDir.resolve("pending");
		this.authFile = configDir.resolve("auth.json");
		this.modVersion = modVersion;
		try {
			Files.createDirectories(pendingDir);
		} catch (IOException e) {
			LOG.error("Can't create {}", pendingDir, e);
		}
		loadAuth();
	}

	// ------------------------------------------------------------------ status for the menu

	public LinkState linkState() { return linkState; }
	public String linkError() { return linkError; }
	public String linkedName() { return linkedName; }
	public int uploadedThisSession() { return uploadedThisSession.get(); }
	public RemoteStats remoteStats() { return remoteStats; }
	public boolean statsLoading() { return statsLoading.get(); }
	public String statsError() { return statsError; }
	public int suspiciousThisSession() { return suspiciousThisSession.get(); }
	public String lastUploadError() { return lastUploadError; }

	private volatile int pendingCache;
	private volatile long pendingCacheAt;

	/** Games saved but not uploaded yet (re-counted at most once a second, since the menu asks every frame). */
	public int pendingCount() {
		long now = System.currentTimeMillis();
		if (now - pendingCacheAt < 1000) return pendingCache;
		pendingCacheAt = now;
		try (Stream<Path> s = Files.list(pendingDir)) {
			pendingCache = (int) s.filter(p -> p.toString().endsWith(".json")).count();
		} catch (IOException e) {
			pendingCache = 0;
		}
		return pendingCache;
	}

	// ------------------------------------------------------------------ public actions (render thread)

	/** Called when joining MCC Island: links the account if needed (this also records the "before" stats). */
	public void ensureLinked(Minecraft client) {
		UUID profileId = client.getUser().getProfileId();
		String expectedUuid = profileId == null ? null : profileId.toString();
		boolean valid = token != null && expectedUuid != null && expectedUuid.equalsIgnoreCase(linkedUuid)
				&& tokenExpiresAt - System.currentTimeMillis() > Duration.ofDays(1).toMillis();
		if (valid) {
			linkState = LinkState.LINKED;
			return;
		}
		if (linkState == LinkState.LINKING) return;
		linkState = LinkState.LINKING;
		worker.execute(() -> link(client));
	}

	/** Whether to (try to) log in now: no login, or the last try failed a minute ago. */
	public boolean needsLink(long now) {
		return linkState == LinkState.NOT_LINKED || (linkState == LinkState.FAILED && now - linkFailedAt > LINK_RETRY_MS);
	}

	/** Called on the upload thread for every game the backend took. */
	public void setOnUploaded(UploadListener listener) {
		onUploaded = listener;
	}

	/**
	 * Saves a finished game and uploads it in the background. The (small) file is written right away: a game that
	 * ends because Minecraft is closing would be lost if that waited for the upload thread.
	 */
	public void submit(GameRecord game) {
		if (!SkyBattleStatsClient.settings().uploadEnabled) return;
		savePending(game.clientGameId.toString(), game.toJson(modVersion));
		nextAttemptAt = 0;
	}

	void savePending(String gameId, String json) {
		Path tmp = pendingDir.resolve(gameId + ".tmp"); // not .json, so a half-written file is never uploaded
		try {
			Files.writeString(tmp, json, StandardCharsets.UTF_8);
			Files.move(tmp, pendingDir.resolve(gameId + ".json"), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			LOG.error("Couldn't save game {} for upload", gameId, e);
		}
	}

	/** Loads daily / monthly / lifetime stats if they're missing or older than a minute. */
	public void requestStatsIfStale() {
		if (token == null) {
			statsError = "Join MCC Island once to link your account";
			return;
		}
		long now = System.currentTimeMillis();
		if (now < statsRetryAt || (remoteStats != null && now - remoteStatsAt < 60_000)) return;
		if (!statsLoading.compareAndSet(false, true)) return;
		String sessionToken = token;
		statsWorker.execute(() -> {
			try {
				Result r = rawPost("stats", "{}", sessionToken);
				if (r.status == 200) {
					remoteStats = RemoteStats.parse(r.body);
					remoteStatsAt = System.currentTimeMillis();
					statsError = "";
				} else if (r.status == 401) {
					forgetLogin(sessionToken);
					statsError = "Login expired: rejoin MCC Island";
				} else {
					statsError = "Couldn't load stats (" + r.status + ")";
				}
			} catch (Exception e) {
				statsError = "Couldn't load stats: " + shortMessage(e);
			} finally {
				statsRetryAt = statsError.isEmpty() ? 0 : System.currentTimeMillis() + STATS_RETRY_MS;
				statsLoading.set(false);
			}
		});
	}

	/** The backend doesn't know this login any more: the mod logs in again (see SkyBattleStatsClient.onTick). */
	private synchronized void forgetLogin(String usedToken) {
		if (usedToken == null || !usedToken.equals(token)) return; // a new login is already there
		token = null;
		linkState = LinkState.NOT_LINKED;
		try {
			Files.deleteIfExists(authFile);
		} catch (IOException e) {
			LOG.debug("Couldn't delete {}", authFile, e);
		}
	}

	/** /skb &lt;player&gt;: loads that player's lifetime stats in the background. */
	public LookupState lookup(String username) {
		LookupState state = new LookupState(username);
		if (token == null) {
			state.error = "Join MCC Island once to link your account";
			state.loading = false;
			return state;
		}
		String sessionToken = token;
		statsWorker.execute(() -> {
			try {
				JsonObject body = new JsonObject();
				body.addProperty("username", username);
				Result r = rawPost("lookup", body.toString(), sessionToken);
				switch (r.status) {
					case 200 -> state.result = RemoteStats.parseLookup(r.body);
					case 401 -> {
						forgetLogin(sessionToken);
						state.error = "Login expired: rejoin MCC Island";
					}
					case 429 -> state.error = "Too many lookups, wait a minute";
					case 503 -> state.error = "MCC Island's API isn't answering, try again soon";
					default -> state.error = "Couldn't load stats (" + r.status + ")";
				}
			} catch (Exception e) {
				state.error = "Couldn't load stats: " + shortMessage(e);
			} finally {
				state.loading = false;
			}
		});
		return state;
	}

	/** Called every client tick; starts an upload round when it's time. */
	public void tick(long now) {
		if (!SkyBattleStatsClient.settings().uploadEnabled) return;
		if (now < nextAttemptAt || token == null || busy.get()) return;
		nextAttemptAt = now + RETRY_MS;
		busy.set(true);
		worker.execute(() -> {
			try {
				uploadPending();
			} finally {
				busy.set(false);
			}
		});
	}

	// ------------------------------------------------------------------ worker thread

	private void link(Minecraft client) {
		try {
			JsonObject ch = post("challenge", "{}", null);
			String serverId = ch.get("serverId").getAsString();
			// Same call the game makes when you join an online-mode server. Throws if the account isn't a real Mojang account.
			client.services().sessionService().joinServer(client.getUser().getProfileId(), client.getUser().getAccessToken(), serverId);
			JsonObject body = new JsonObject();
			body.addProperty("username", client.getUser().getName());
			body.addProperty("serverId", serverId);
			body.addProperty("modVersion", modVersion);
			JsonObject res = post("verify", body.toString(), null);
			token = res.get("token").getAsString();
			linkedUuid = res.get("uuid").getAsString();
			linkedName = res.get("username").getAsString();
			tokenExpiresAt = OffsetDateTime.parse(res.get("expiresAt").getAsString().replace(" ", "T")).toInstant().toEpochMilli();
			saveAuth();
			linkState = LinkState.LINKED;
			linkError = "";
			nextAttemptAt = 0;
			statsRetryAt = 0;
			LOG.info("Linked as {}", linkedName);
		} catch (Exception e) {
			linkFailedAt = System.currentTimeMillis();
			linkState = LinkState.FAILED;
			linkError = shortMessage(e);
			LOG.warn("Couldn't link account: {}", linkError);
		}
	}

	void uploadPending() {
		Path[] files;
		try (Stream<Path> s = Files.list(pendingDir)) {
			files = s.filter(p -> p.toString().endsWith(".json")).sorted().toArray(Path[]::new);
		} catch (IOException e) {
			return;
		}
		int failures = 0;
		for (Path f : files) {
			String sessionToken = token;
			if (sessionToken == null) return;
			try {
				String json = Files.readString(f, StandardCharsets.UTF_8);
				long askedAt = System.currentTimeMillis();
				Result r = rawPost("submit", json, sessionToken);
				if (r.status == 200) {
					Files.deleteIfExists(f);
					uploadedThisSession.incrementAndGet();
					remoteStatsAt = 0; // daily / monthly numbers changed
					lastUploadError = "";
					if (r.body.contains("\"verification\":\"suspicious\"")) suspiciousThisSession.incrementAndGet();
					notifyUploaded(f, r.body, askedAt);
				} else if (r.status == 401) {
					forgetLogin(sessionToken);
					lastUploadError = "Login expired";
					return;
				} else if (r.status == 422 || r.status == 409 || r.status == 400) {
					// The backend will never accept this one; keep a copy for debugging and move on.
					setAside(f);
					lastUploadError = "A game was rejected (" + r.status + ")";
					LOG.warn("Backend rejected {}: {}", f.getFileName(), r.body);
				} else if (r.status == 429 || ++failures >= 3) {
					lastUploadError = "Server busy (" + r.status + "), will retry";
					return; // try again in a minute
				} else {
					// One game the server can't take right now (5xx) mustn't hold up the games after it.
					lastUploadError = "Server busy (" + r.status + "), will retry";
				}
				Thread.sleep(spacingMs);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			} catch (Exception e) {
				lastUploadError = shortMessage(e); // can't reach the backend: try again in a minute
				return;
			}
		}
	}

	private void notifyUploaded(Path f, String body, long askedAt) {
		UploadListener listener = onUploaded;
		if (listener == null) return;
		try {
			String name = f.getFileName().toString();
			listener.uploaded(name.substring(0, name.length() - ".json".length()), JsonParser.parseString(body).getAsJsonObject(), askedAt);
		} catch (Exception e) {
			LOG.debug("Couldn't read the backend's answer for {}", f.getFileName(), e);
		}
	}

	/** Moves a game the backend refused out of the queue (kept as rejected-*.json for debugging). */
	private void setAside(Path f) {
		try {
			Files.move(f, dir.resolve("rejected-" + f.getFileName()), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			try {
				Files.deleteIfExists(f); // never let one file block the queue
			} catch (IOException ignored) {
				// nothing else to do
			}
		}
	}

	private record Result(int status, String body) {
	}

	private Result rawPost(String route, String json, String sessionToken) throws IOException, InterruptedException {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + "/" + route))
				.timeout(Duration.ofSeconds(30))
				.header("Content-Type", "application/json")
				.header("User-Agent", "SkyBattleStats/" + modVersion)
				.POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
		if (sessionToken != null) b.header("X-Session-Token", sessionToken);
		HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		return new Result(res.statusCode(), res.body());
	}

	private JsonObject post(String route, String json, String sessionToken) throws IOException, InterruptedException {
		Result r = rawPost(route, json, sessionToken);
		if (r.status != 200) throw new IOException(route + " failed (" + r.status + "): " + r.body);
		return JsonParser.parseString(r.body).getAsJsonObject();
	}

	// ------------------------------------------------------------------ saved login

	private void loadAuth() {
		try {
			if (!Files.exists(authFile)) return;
			JsonObject o = JsonParser.parseString(Files.readString(authFile, StandardCharsets.UTF_8)).getAsJsonObject();
			token = o.get("token").getAsString();
			linkedUuid = o.get("uuid").getAsString();
			linkedName = o.get("username").getAsString();
			tokenExpiresAt = o.get("expiresAt").getAsLong();
		} catch (Exception e) {
			LOG.warn("Ignoring unreadable {}", authFile);
			token = null;
		}
	}

	private void saveAuth() {
		JsonObject o = new JsonObject();
		o.addProperty("token", token);
		o.addProperty("uuid", linkedUuid);
		o.addProperty("username", linkedName);
		o.addProperty("expiresAt", tokenExpiresAt);
		try {
			Files.writeString(authFile, o.toString(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LOG.error("Couldn't save {}", authFile, e);
		}
	}

	private static String shortMessage(Exception e) {
		String m = e.getMessage();
		if (m == null || m.isBlank()) m = e.getClass().getSimpleName();
		return m.length() > 80 ? m.substring(0, 80) + "…" : m;
	}
}
