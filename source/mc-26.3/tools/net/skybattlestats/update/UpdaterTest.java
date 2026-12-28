package net.skybattlestats.update;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Tests the in-game updater against a fake GitHub on this PC: finding the right jar, the download (GitHub sends it
 * on to another address), the checks, and replacing the old jar when the game closes. See README "Testing".
 */
public class UpdaterTest {
	private static int failures, checks;
	private static final AtomicReference<String> releases = new AtomicReference<>("[]");
	private static volatile int status = 200;
	private static volatile byte[] served = new byte[0];
	private static volatile String userAgent;
	private static String base, downloads;

	public static void main(String[] args) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		base = "http://127.0.0.1:" + server.getAddress().getPort();
		downloads = base + "/dl/";
		server.createContext("/repos/" + Updater.GITHUB_REPO + "/releases", x -> {
			userAgent = x.getRequestHeaders().getFirst("User-Agent");
			answer(x, status, releases.get().getBytes(StandardCharsets.UTF_8));
		});
		server.createContext("/dl/", x -> {
			x.getResponseHeaders().add("Location", base + "/fileserver/abc");
			answer(x, 302, new byte[0]);
		});
		server.createContext("/fileserver/", x -> answer(x, 200, served));
		server.start();
		try {
			choosing();
			fullUpdate();
			refused();
			answers();
		} finally {
			server.stop(0);
		}
		System.out.println(failures == 0 ? "ALL " + checks + " UPDATER CHECKS PASSED" : failures + " of " + checks + " FAILED");
		System.exit(failures == 0 ? 0 : 1);
	}

	/** Which file is offered to which Minecraft version. */
	private static void choosing() {
		String three = release("1.8.6", false, false, asset("skybattlestats-mc1.21.11-1.8.6.jar"),
				asset("skybattlestats-mc26.2-1.8.6-sources.jar"), asset("skybattlestats-mc26.3-1.8.6.jar"), asset("skybattlestats-mc26.2-1.8.6.jar"));
		for (String mc : List.of("26.2", "26.3", "1.21.11")) {
			Updater.Release r = pick("[" + three + "]", mc);
			check("gets its own jar on " + mc, r != null && r.version().equals("1.8.6") && r.url().endsWith("/skybattlestats-mc" + mc + "-1.8.6.jar"));
		}
		check("26.2.1 gets the 26.2 jar", pick("[" + three + "]", "26.2.1") != null);
		check("26.20 doesn't get the 26.2 jar", pick("[" + three + "]", "26.20") == null);
		check("1.21.1 doesn't get the 1.21.11 jar", pick("[" + three + "]", "1.21.1") == null);
		check("26.4: nothing", pick("[" + three + "]", "26.4") == null);
		String both = release("1.8.6", false, false, asset("skybattlestats-mc26.2-1.8.6.jar"), asset("skybattlestats-mc26.2.1-1.8.6.jar"));
		check("the exact Minecraft version wins", pick("[" + both + "]", "26.2.1").mcVersion().equals("26.2.1"));

		String old = release("1.8.9", false, false, asset("skybattlestats-mc26.2-1.8.9.jar"));
		String newer = release("v1.8.10", false, false, asset("skybattlestats-mc26.2-1.8.10.jar"));
		check("1.8.10 is newer than 1.8.9, any order", pick("[" + old + "," + newer + "]", "26.2").version().equals("1.8.10")
				&& pick("[" + newer + "," + old + "]", "26.2").version().equals("1.8.10"));
		String only263 = release("1.9.0", false, false, asset("skybattlestats-mc26.3-1.9.0.jar"));
		check("a release without a 26.2 jar is skipped on 26.2", pick("[" + only263 + "," + old + "]", "26.2").version().equals("1.8.9"));
		check("drafts and pre-releases aren't offered", pick("[" + release("2.0.0", true, false, asset("skybattlestats-mc26.2-2.0.0.jar")) + ","
				+ release("2.0.1", false, true, asset("skybattlestats-mc26.2-2.0.1.jar")) + "]", "26.2") == null);
		check("tag and file name must agree", pick("[" + release("1.8.7", false, false, asset("skybattlestats-mc26.2-1.8.6.jar")) + "]", "26.2") == null);
		check("odd tags are skipped", pick("[" + release("beta-3", false, false, asset("skybattlestats-mc26.2-1.8.6.jar")) + "]", "26.2") == null);
		check("no checksum: not offered", pick("[" + release("1.8.6", false, false, asset("skybattlestats-mc26.2-1.8.6.jar").replaceAll("\"digest\":\"[^\"]*\"", "\"digest\":null")) + "]", "26.2") == null);
		check("unfinished upload: not offered", pick("[" + release("1.8.6", false, false, asset("skybattlestats-mc26.2-1.8.6.jar").replace("uploaded", "starter")) + "]", "26.2") == null);
		check("other download address: not offered", pick("[" + release("1.8.6", false, false, asset("skybattlestats-mc26.2-1.8.6.jar").replace(downloads, "https://example.com/")) + "]", "26.2") == null);
		check("a broken entry doesn't hide the good one", pick("[{\"tag_name\":\"1.9.9\"},5,null," + old + "]", "26.2").version().equals("1.8.9"));
		check("no releases yet", pick("[]", "26.2") == null);
		check("changelog is shortened to plain text", pick("[" + three + "]", "26.2").changelog().equals("What's new · Party fix"));
	}

	private static void fullUpdate() throws Exception {
		Path root = Files.createTempDirectory("updater-test");
		Path mods = Files.createDirectories(root.resolve("mods"));
		Path running = mods.resolve("skybattlestats-mc26.2-1.8.5.jar");
		Files.write(running, jar("skybattlestats", "1.8.5"));
		Files.writeString(mods.resolve("othermod.jar"), "other");
		served = jar("skybattlestats", "1.8.6");
		status = 200;
		releases.set("[" + release("1.8.6", false, false, asset("skybattlestats-mc26.2-1.8.6.jar", served)) + "]");

		Updater u = new Updater(root.resolve("config"), base, downloads, "1.8.5", "26.2", running);
		u.checkForUpdates(false);
		waitWhile(u, Updater.State.CHECKING);
		check("finds the update", u.state() == Updater.State.AVAILABLE && u.latest().version().equals("1.8.6"));
		check("says who is asking", ("skybattlestats/1.8.5 (github.com/" + Updater.GITHUB_REPO + ")").equals(userAgent));
		check("nothing is downloaded before the click", !Files.exists(u.stagedJar("1.8.6")));
		check("the click starts the download", u.userRequestedUpdate().startsWith("Downloading SkyBattle Stats 1.8.6"));
		waitWhile(u, Updater.State.DOWNLOADING);
		check("downloaded through GitHub's redirect", u.state() == Updater.State.READY && Files.exists(u.stagedJar("1.8.6")));
		check("the old jar stays while the game runs", Files.exists(running));
		u.installOnExit();
		check("only the new jar is left after closing", names(mods).equals(List.of("othermod.jar", "skybattlestats-1.8.6.jar")));
		Path now = mods.resolve("skybattlestats-1.8.6.jar");
		check("it's the right file", java.util.Arrays.equals(Files.readAllBytes(now), served));

		Updater next = new Updater(root.resolve("config"), base, downloads, "1.8.6", "26.2", now);
		check("next start says it was updated", "1.8.6".equals(next.justUpdatedTo()));
		check("the download is cleaned up", !Files.exists(next.stagedJar("1.8.6")));
		next.checkForUpdates(false);
		waitWhile(next, Updater.State.CHECKING);
		check("then it's up to date", next.state() == Updater.State.UP_TO_DATE);
		Updater newer = new Updater(root.resolve("config2"), base, downloads, "1.9.0", "26.2", now);
		newer.checkForUpdates(false);
		waitWhile(newer, Updater.State.CHECKING);
		check("never goes back to an older version", newer.state() == Updater.State.UP_TO_DATE);
	}

	/** Files that don't match must never be installed. */
	private static void refused() throws Exception {
		byte[] good = jar("skybattlestats", "1.8.6");
		byte[] changed = good.clone();
		changed[changed.length / 2] ^= 1;
		tryBad("a changed file", good, changed);
		tryBad("a cut-off file", good, java.util.Arrays.copyOf(good, good.length - 10));
		tryBad("a longer file", good, java.util.Arrays.copyOf(good, good.length + 10));
		byte[] wrong = jar("skybattlestats", "1.8.4");
		tryBad("a jar of another version", wrong, wrong);
		byte[] other = jar("othermod", "1.8.6");
		tryBad("another mod's jar", other, other);
	}

	private static void tryBad(String what, byte[] listed, byte[] sent) throws Exception {
		Path root = Files.createTempDirectory("updater-test");
		Path mods = Files.createDirectories(root.resolve("mods"));
		Path running = Files.write(mods.resolve("skybattlestats-1.8.5.jar"), jar("skybattlestats", "1.8.5"));
		served = sent;
		releases.set("[" + release("1.8.6", false, false, asset("skybattlestats-mc26.2-1.8.6.jar", listed)) + "]");
		Updater u = new Updater(root.resolve("config"), base, downloads, "1.8.5", "26.2", running);
		u.checkForUpdates(true); // "true" downloads right away
		waitWhile(u, Updater.State.CHECKING);
		waitWhile(u, Updater.State.DOWNLOADING);
		u.installOnExit();
		check("refuses " + what, u.state() == Updater.State.FAILED && names(mods).equals(List.of("skybattlestats-1.8.5.jar")));
	}

	/** GitHub not reachable or not answering normally. */
	private static void answers() throws Exception {
		Path root = Files.createTempDirectory("updater-test");
		Path running = Files.write(root.resolve("skybattlestats-1.8.5.jar"), jar("skybattlestats", "1.8.5"));
		for (int code : new int[]{404, 403, 429, 500}) {
			status = code;
			Updater u = new Updater(root.resolve("c" + code), base, downloads, "1.8.5", "26.2", running);
			u.checkForUpdates(false);
			waitWhile(u, Updater.State.CHECKING);
			check("GitHub answers " + code + ": quiet, no crash", u.state() == (code == 404 ? Updater.State.UP_TO_DATE : Updater.State.FAILED) && u.pollNotice() == null);
		}
		status = 200;
		// A download prepared by 1.8.4 (from Modrinth) is dropped, not misread.
		Path dir = Files.createDirectories(root.resolve("c-old/update"));
		Files.writeString(dir.resolve("staged.json"), "{\"version\":\"1.8.7\",\"mcVersion\":\"26.2\",\"size\":5,\"sha512\":\"" + "a".repeat(128) + "\",\"url\":\"https://cdn.modrinth.com/x\",\"attempts\":0}");
		Updater u = new Updater(root.resolve("c-old"), base, downloads, "1.8.5", "26.2", running);
		check("an old prepared download is dropped", u.staged() == null && u.state() == Updater.State.IDLE && !Files.exists(dir.resolve("staged.json")));
	}

	// ------------------------------------------------------------------ helpers

	private static Updater.Release pick(String json, String mc) {
		return Updater.newestRelease(com.google.gson.JsonParser.parseString(json), mc, downloads);
	}

	private static String release(String tag, boolean draft, boolean pre, String... assets) {
		return "{\"tag_name\":\"" + tag + "\",\"draft\":" + draft + ",\"prerelease\":" + pre
				+ ",\"body\":\"## What's new\\r\\n- **Party** fix\\r\\n\",\"assets\":[" + String.join(",", assets) + "]}";
	}

	private static String asset(String name) {
		return asset(name, new byte[]{1, 2, 3});
	}

	private static String asset(String name, byte[] content) {
		return "{\"name\":\"" + name + "\",\"state\":\"uploaded\",\"size\":" + content.length + ",\"digest\":\"sha256:" + ReleaseSigning.sha256Hex(content)
				+ "\",\"browser_download_url\":\"" + downloads + "x/" + name + "\"}";
	}

	private static byte[] jar(String id, String version) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(out)) {
			zip.putNextEntry(new ZipEntry("fabric.mod.json"));
			zip.write(("{\"id\":\"" + id + "\",\"version\":\"" + version + "\"}").getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		return out.toByteArray();
	}

	private static List<String> names(Path dir) throws IOException {
		try (Stream<Path> s = Files.list(dir)) {
			return s.map(p -> p.getFileName().toString()).sorted().toList();
		}
	}

	private static void waitWhile(Updater u, Updater.State s) throws InterruptedException {
		for (int i = 0; i < 500 && u.state() == s; i++) Thread.sleep(10);
	}

	private static void answer(HttpExchange x, int code, byte[] body) throws IOException {
		x.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
		if (body.length > 0) x.getResponseBody().write(body);
		x.close();
	}

	private static void check(String what, boolean ok) {
		checks++;
		if (!ok) failures++;
		System.out.println((ok ? "ok    " : "FAIL  ") + what);
	}
}
