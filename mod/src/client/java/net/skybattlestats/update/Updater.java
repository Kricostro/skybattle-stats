package net.skybattlestats.update;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-game updates from Modrinth (modrinth.com/mod/skybattlestats). At launch the mod asks Modrinth for the
 * newest release for this Minecraft version. If there is one, the player is asked (title screen popup,
 * or a chat message with an [Update] button). Clicking Update downloads the jar from Modrinth's CDN in
 * the background and checks it: size and SHA-512 must match what Modrinth lists, and it must really be
 * SkyBattle Stats of that version. When Minecraft closes, the old jar is replaced ({@link UpdateInstaller}),
 * so the new version runs from the next launch.
 * <p>
 * Only versions on the "Release" channel are used (Beta / Alpha versions are ignored).
 * (Versions 1.4.0 - 1.7.1 updated from the mod's own server instead; 1.8.0 is published there too, once,
 * so those copies can move over to Modrinth.)
 * <p>
 * Files: config/skybattlestats/update/ holds the downloaded jar and staged.json until it's installed.
 * No Minecraft classes here (the menus and chat messages are in UpdateUi).
 */
public final class Updater {
	public enum State {
		/** This copy can't update itself (not running from a jar, or a development build). */
		DISABLED,
		IDLE, CHECKING, UP_TO_DATE,
		/** A newer version exists and hasn't been downloaded yet. */
		AVAILABLE,
		DOWNLOADING,
		/** Downloaded and checked: installed when the game closes. */
		READY,
		/** Download or check failed (see {@link #error()}). */
		FAILED,
		/** Installing didn't work twice: the player has to move the jar by hand. */
		MANUAL
	}

	/** A version on Modrinth: its jar's download link, size and SHA-512 (hex), and a short changelog. */
	public record Release(String version, String mcVersion, long size, String sha512, String url, String changelog) {}

	public static final String MODRINTH_PROJECT = "skybattlestats";
	public static final String MODRINTH_API = "https://api.modrinth.com/v2";
	/** Downloads are only accepted from here. */
	public static final String MODRINTH_CDN = "https://cdn.modrinth.com/";

	/** A message for the player (shown as a toast, and in chat when in a world). */
	public record Notice(String title, String text) {}

	private static final Logger LOG = LoggerFactory.getLogger("SkyBattleStats");
	private static final long MAX_JAR_BYTES = 16L * 1024 * 1024;
	private static final int MAX_INSTALL_ATTEMPTS = 2;

	private final String apiBase;
	private final String allowedDownloads;
	private final String currentVersion;
	private final String mcVersion;
	private final Path dir;
	private final Path currentJar;
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "SkyBattleStats-updater");
		t.setDaemon(true);
		return t;
	});

	private volatile State state;
	private volatile String disabledReason = "";
	private volatile String error = "";
	private volatile int progress;
	private volatile Release latest;
	private volatile Release staged;
	private volatile int stagedAttempts;
	private volatile boolean downloadAfterCheck;
	private volatile String justUpdatedTo;
	private volatile String justUpdatedChangelog = "";
	private final Queue<Notice> notices = new ConcurrentLinkedQueue<>();
	private final AtomicBoolean installDone = new AtomicBoolean();

	/**
	 * @param apiBase          Modrinth's API ({@link #MODRINTH_API}; tests use a local server)
	 * @param allowedDownloads downloads must start with this ({@link #MODRINTH_CDN})
	 * @param currentJar       the jar this mod was loaded from, or null if unknown (e.g. a dev environment)
	 */
	public Updater(Path configDir, String apiBase, String allowedDownloads, String currentVersion, String mcVersion, Path currentJar) {
		this.dir = configDir.resolve("update");
		this.apiBase = apiBase;
		this.allowedDownloads = allowedDownloads;
		this.currentVersion = currentVersion;
		this.mcVersion = mcVersion;
		this.currentJar = currentJar;
		if (currentJar == null) {
			state = State.DISABLED;
			disabledReason = "the mod isn't running from a .jar file";
		} else if (!ReleaseSigning.isVersion(currentVersion)) {
			state = State.DISABLED;
			disabledReason = "this is a development build (" + currentVersion + ")";
		} else {
			state = State.IDLE;
		}
		loadStaged();
	}

	// ------------------------------------------------------------------ status

	public State state() { return state; }
	public String error() { return error; }
	public String disabledReason() { return disabledReason; }
	public int progress() { return progress; }
	public String currentVersion() { return currentVersion; }
	public Release latest() { return latest; }
	public Release staged() { return staged; }
	/** Set right after an update was installed (for a one-time "updated" message). */
	public String justUpdatedTo() { return justUpdatedTo; }
	public String justUpdatedChangelog() { return justUpdatedChangelog; }
	public Notice pollNotice() { return notices.poll(); }
	public Path stagedJar(String version) { return dir.resolve("skybattlestats-" + version + ".jar"); }

	// ------------------------------------------------------------------ actions

	/** Asks the backend for the newest release (in the background). */
	public void checkForUpdates(boolean userAsked) {
		State s = state;
		if (s == State.DISABLED) {
			if (userAsked) notices.add(new Notice("Can't update", "Auto-update isn't available: " + disabledReason + "."));
			return;
		}
		if (s == State.CHECKING || s == State.DOWNLOADING) return;
		if (userAsked) downloadAfterCheck = true;
		state = State.CHECKING;
		worker.execute(() -> {
			try {
				Release r = fetchLatest();
				latest = r;
				Release have = staged;
				String newest = have != null ? have.version() : currentVersion;
				if (r != null && ReleaseSigning.compareVersions(r.version(), newest) > 0) {
					state = State.AVAILABLE;
					LOG.info("SkyBattle Stats {} is available (running {})", r.version(), currentVersion);
					if (downloadAfterCheck) startDownload();
				} else {
					state = have == null ? State.UP_TO_DATE : (stagedAttempts >= MAX_INSTALL_ATTEMPTS ? State.MANUAL : State.READY);
					if (downloadAfterCheck && have == null) {
						notices.add(new Notice("No update", "You have the newest version (" + currentVersion + ")."));
					} else if (downloadAfterCheck) {
						notices.add(readyNotice(have));
					}
				}
			} catch (Exception e) {
				error = "couldn't check for updates (" + shortMessage(e) + ")";
				Release have = staged;
				state = have == null ? State.FAILED : (stagedAttempts >= MAX_INSTALL_ATTEMPTS ? State.MANUAL : State.READY);
				if (downloadAfterCheck) notices.add(new Notice("Update failed", capitalize(error)));
				LOG.warn("Update check failed: {}", e.toString());
			} finally {
				downloadAfterCheck = false;
			}
		});
	}

	/** Downloads and checks the newest release (in the background). */
	public void startDownload() {
		Release r = latest;
		if (r == null || state == State.DISABLED || state == State.DOWNLOADING) return;
		Release have = staged;
		if (have != null && have.version().equals(r.version())) {
			state = State.READY;
			return;
		}
		state = State.DOWNLOADING;
		progress = 0;
		worker.execute(() -> {
			try {
				byte[] jar = download(r);
				String problem = problemWith(jar, r);
				if (problem != null) throw new IOException(problem);
				Files.createDirectories(dir);
				Path target = stagedJar(r.version());
				Path part = dir.resolve(target.getFileName() + ".part");
				Files.write(part, jar);
				Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
				if (have != null && !have.version().equals(r.version())) Files.deleteIfExists(stagedJar(have.version()));
				writeStaged(r, 0);
				staged = r;
				stagedAttempts = 0;
				state = State.READY;
				LOG.info("Downloaded SkyBattle Stats {} from Modrinth ({} bytes, checksum OK)", r.version(), jar.length);
				notices.add(readyNotice(r));
			} catch (Exception e) {
				error = shortMessage(e);
				state = State.FAILED;
				LOG.warn("Update download failed: {}", e.toString());
				notices.add(new Notice("Update failed", capitalize(error)));
			}
		});
	}

	/** The menu's update button and the chat [Update] button. Returns what to tell the player now. */
	public String userRequestedUpdate() {
		Release r = latest;
		return switch (state) {
			case DISABLED -> "Auto-update isn't available: " + disabledReason + ".";
			case CHECKING -> {
				downloadAfterCheck = true;
				yield "Checking for updates…";
			}
			case DOWNLOADING -> "Already downloading the update (" + progress + "%).";
			case AVAILABLE -> {
				startDownload();
				yield "Downloading SkyBattle Stats " + r.version() + "…";
			}
			case READY -> readyNotice(staged).text();
			case MANUAL -> manualText();
			case FAILED -> {
				if (r != null && ReleaseSigning.compareVersions(r.version(), currentVersion) > 0) {
					startDownload();
					yield "Trying the download again…";
				}
				checkForUpdates(true);
				yield "Checking for updates…";
			}
			case IDLE, UP_TO_DATE -> {
				checkForUpdates(true);
				yield "Checking for updates…";
			}
		};
	}

	public String manualText() {
		Release s = staged;
		if (s == null) return "Couldn't install the update automatically.";
		return "Couldn't replace the mod file automatically. Put " + stagedJar(s.version()) + " in your mods folder"
				+ (currentJar != null ? " and delete " + currentJar.getFileName() : "") + ".";
	}

	/**
	 * Called when Minecraft closes (and from a shutdown hook, whichever comes first):
	 * swaps in the downloaded jar so the next launch runs the new version.
	 */
	public void installOnExit() {
		if (!installDone.compareAndSet(false, true)) return;
		Release r = staged;
		if (r == null || currentJar == null || state == State.DISABLED || state == State.MANUAL) return;
		Path jar = stagedJar(r.version());
		try {
			String problem = Files.isRegularFile(jar) ? problemWith(Files.readAllBytes(jar), r) : "file missing";
			if (problem != null) {
				LOG.warn("Not installing SkyBattle Stats {}: {}", r.version(), problem);
				deleteStaged(r);
				return;
			}
			writeStaged(r, stagedAttempts + 1);
			try {
				Path target = UpdateInstaller.install(currentJar, jar, r.version());
				LOG.info("Installed SkyBattle Stats {} as {} (runs from the next launch)", r.version(), target);
			} catch (UpdateInstaller.LockedException e) {
				UpdateInstaller.startHelper(currentJar, jar, r.version(), dir);
				LOG.info("SkyBattle Stats {} will be installed as soon as Minecraft has closed", r.version());
			}
		} catch (Exception e) {
			LOG.error("Couldn't install SkyBattle Stats {}", r.version(), e);
		}
	}

	// ------------------------------------------------------------------ checks

	/** Why a downloaded jar must not be installed, or null if it's fine. */
	String problemWith(byte[] jar, Release r) throws IOException {
		if (jar.length != r.size()) return "the download is incomplete";
		if (!ReleaseSigning.sha512Hex(jar).equals(r.sha512())) return "the download is corrupted (checksum mismatch)";
		if (!mcMatches(r.mcVersion())) return "that version is for Minecraft " + r.mcVersion();
		String[] idVersion = ReleaseSigning.readModIdAndVersion(jar);
		if (idVersion == null || !ReleaseSigning.MOD_ID.equals(idVersion[0]) || !r.version().equals(idVersion[1])) {
			return "the downloaded file isn't SkyBattle Stats " + r.version();
		}
		return null;
	}

	private boolean mcMatches(String releaseMc) {
		return mcVersion.equals(releaseMc) || mcVersion.startsWith(releaseMc + ".");
	}

	// ------------------------------------------------------------------ network

	/** The newest Release-channel version on Modrinth that works on this Minecraft version, or null. */
	private Release fetchLatest() throws IOException, InterruptedException {
		String loaders = URLEncoder.encode("[\"fabric\"]", StandardCharsets.UTF_8);
		URI uri = URI.create(apiBase + "/project/" + MODRINTH_PROJECT + "/version?loaders=" + loaders);
		HttpResponse<String> res = http.send(get(uri).timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (res.statusCode() == 404) return null; // project not public (yet)
		if (res.statusCode() != 200) throw new IOException("Modrinth answered HTTP " + res.statusCode());
		return newestRelease(JsonParser.parseString(res.body()), mcVersion, allowedDownloads);
	}

	/** Picks the newest usable version from Modrinth's version list. */
	static Release newestRelease(JsonElement list, String mcVersion, String allowedDownloads) {
		if (list == null || !list.isJsonArray()) return null;
		Release best = null;
		for (JsonElement e : list.getAsJsonArray()) {
			try {
				JsonObject v = e.getAsJsonObject();
				if (!"release".equals(str(v, "version_type"))) continue; // betas / alphas aren't offered
				String status = str(v, "status");
				if (status != null && !status.equals("listed")) continue; // archived, drafts…
				String number = str(v, "version_number");
				if (number != null && number.startsWith("v")) number = number.substring(1);
				if (!ReleaseSigning.isVersion(number)) continue;
				String mc = null;
				for (JsonElement gv : v.get("game_versions").getAsJsonArray()) {
					String g = gv.getAsString();
					if (mcVersion.equals(g) || mcVersion.startsWith(g + ".")) {
						mc = g;
						break;
					}
				}
				if (mc == null) continue;
				JsonObject file = null;
				for (JsonElement fe : v.get("files").getAsJsonArray()) {
					JsonObject f = fe.getAsJsonObject();
					String name = str(f, "filename");
					String type = str(f, "file_type"); // sources-jar, dev-jar, … are not the mod
					if (name == null || !name.endsWith(".jar") || name.endsWith("-sources.jar") || (type != null && !type.equals("unknown"))) continue;
					if (file == null || f.has("primary") && f.get("primary").getAsBoolean()) file = f;
				}
				if (file == null) continue;
				String url = str(file, "url");
				String sha512 = file.get("hashes").getAsJsonObject().get("sha512").getAsString().toLowerCase(java.util.Locale.ROOT);
				long size = file.get("size").getAsLong();
				if (url == null || !url.startsWith(allowedDownloads) || !sha512.matches("[0-9a-f]{128}") || size <= 0 || size > MAX_JAR_BYTES) continue;
				Release r = new Release(number, mc, size, sha512, url, shortChangelog(str(v, "changelog")));
				if (best == null || ReleaseSigning.compareVersions(r.version(), best.version()) > 0) best = r;
			} catch (RuntimeException ignored) {
				// skip versions that look different from what we expect
			}
		}
		return best;
	}

	/** The first few lines of a (Markdown) changelog as plain text, for the popup and chat. */
	static String shortChangelog(String markdown) {
		if (markdown == null) return "";
		StringBuilder out = new StringBuilder();
		for (String line : markdown.split("\\R")) {
			String t = line.replaceAll("^\\s*(#+|[-*+]|\\d+\\.)\\s*", "").replaceAll("[*_`]", "").trim();
			if (t.isEmpty()) continue;
			if (out.length() > 0) out.append(" · ");
			out.append(t);
			if (out.length() > 180) break;
		}
		return out.length() > 200 ? out.substring(0, 199) + "…" : out.toString();
	}

	private byte[] download(Release r) throws IOException, InterruptedException {
		if (!r.url().startsWith(allowedDownloads)) throw new IOException("unexpected download address");
		HttpResponse<InputStream> res = http.send(get(URI.create(r.url())).timeout(Duration.ofMinutes(3)).build(),
				HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream in = res.body()) {
			if (res.statusCode() != 200) throw new IOException("download failed (HTTP " + res.statusCode() + ")");
			ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(r.size(), MAX_JAR_BYTES));
			byte[] buf = new byte[16 * 1024];
			long total = 0;
			int n;
			while ((n = in.read(buf)) != -1) {
				total += n;
				if (total > r.size()) throw new IOException("the download is bigger than expected");
				out.write(buf, 0, n);
				progress = (int) (total * 100 / r.size());
			}
			return out.toByteArray();
		}
	}

	/** Modrinth asks for a User-Agent that says which project is calling. */
	private HttpRequest.Builder get(URI uri) {
		return HttpRequest.newBuilder(uri)
				.header("User-Agent", "Kricostro/skybattlestats/" + currentVersion + " (modrinth.com/mod/skybattlestats)")
				.GET();
	}

	private static String str(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e == null || e.isJsonNull() ? null : e.getAsString();
	}

	/** staged.json (written by this class). */
	static Release parseRelease(JsonObject o) {
		try {
			Release r = new Release(o.get("version").getAsString(), o.get("mcVersion").getAsString(), o.get("size").getAsLong(),
					o.get("sha512").getAsString(), o.get("url").getAsString(),
					o.has("changelog") && !o.get("changelog").isJsonNull() ? o.get("changelog").getAsString() : "");
			boolean ok = ReleaseSigning.isVersion(r.version()) && r.mcVersion().matches("[0-9][0-9A-Za-z.\\-]{0,31}")
					&& r.size() > 0 && r.size() <= MAX_JAR_BYTES && r.sha512().matches("[0-9a-f]{128}");
			return ok ? r : null;
		} catch (Exception e) {
			return null; // also older staged.json files (from the signed-update versions): just dropped
		}
	}

	// ------------------------------------------------------------------ staged.json

	private Path stagedInfo() {
		return dir.resolve("staged.json");
	}

	private void loadStaged() {
		Path info = stagedInfo();
		if (!Files.isRegularFile(info)) return;
		try {
			JsonObject o = JsonParser.parseString(Files.readString(info, StandardCharsets.UTF_8)).getAsJsonObject();
			Release r = parseRelease(o);
			int attempts = o.has("attempts") ? o.get("attempts").getAsInt() : 0;
			if (r == null) {
				Files.deleteIfExists(info);
				return;
			}
			int cmp = ReleaseSigning.compareVersions(r.version(), currentVersion);
			if (cmp <= 0) {
				// Already running this version (or newer): the update went through.
				if (cmp == 0 && attempts > 0) {
					justUpdatedTo = r.version();
					justUpdatedChangelog = r.changelog();
				}
				deleteStaged(r);
				Files.deleteIfExists(dir.resolve("installer-helper.jar"));
				return;
			}
			if (state == State.DISABLED) return;
			Path jar = stagedJar(r.version());
			if (!Files.isRegularFile(jar) || problemWith(Files.readAllBytes(jar), r) != null) {
				deleteStaged(r);
				return;
			}
			staged = r;
			stagedAttempts = attempts;
			if (attempts >= MAX_INSTALL_ATTEMPTS) {
				state = State.MANUAL;
				LOG.warn("SkyBattle Stats {} was installed {} times but the game still runs {}: {}", r.version(), attempts,
						currentVersion, manualText());
				notices.add(new Notice("Update needs you", manualText()));
			} else {
				state = State.READY;
			}
		} catch (Exception e) {
			LOG.warn("Couldn't read {}: {}", info, e.toString());
		}
	}

	private void writeStaged(Release r, int attempts) throws IOException {
		JsonObject o = new JsonObject();
		o.addProperty("version", r.version());
		o.addProperty("mcVersion", r.mcVersion());
		o.addProperty("size", r.size());
		o.addProperty("sha512", r.sha512());
		o.addProperty("url", r.url());
		o.addProperty("changelog", r.changelog());
		o.addProperty("attempts", attempts);
		Files.createDirectories(dir);
		Files.writeString(stagedInfo(), o.toString(), StandardCharsets.UTF_8);
		stagedAttempts = attempts;
	}

	private void deleteStaged(Release r) {
		try {
			Files.deleteIfExists(stagedJar(r.version()));
			Files.deleteIfExists(stagedInfo());
		} catch (IOException e) {
			LOG.debug("Couldn't clean up the update folder", e);
		}
		if (staged == r) staged = null;
	}

	// ------------------------------------------------------------------ helpers

	private Notice readyNotice(Release r) {
		return new Notice("Update downloaded", "SkyBattle Stats " + r.version() + " will be installed when you close Minecraft.");
	}

	private static String shortMessage(Exception e) {
		String m = e.getMessage();
		if (m == null || m.isBlank()) return e.getClass().getSimpleName();
		return m.length() > 120 ? m.substring(0, 120) + "…" : m;
	}

	private static String capitalize(String s) {
		return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}
}
