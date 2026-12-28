package net.skybattlestats.net;

import com.sun.net.httpserver.HttpServer;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

/** The upload queue against a fake backend: which saved games get uploaded, kept, set aside or retried. */
public class UploadQueueTest {
	static int fails;

	static void check(String name, Object got, Object want) {
		boolean ok = String.valueOf(got).equals(String.valueOf(want));
		if (!ok) fails++;
		System.out.println((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  got " + got + " want " + want));
	}

	// The fake backend answers each upload with the next status from this list (200 when it runs out).
	static final Deque<Integer> answers = new ConcurrentLinkedDeque<>();
	static final List<String> uploaded = new ArrayList<>();
	static final AtomicInteger statsAsked = new AtomicInteger();
	static volatile int statsAnswer = 500;

	public static void main(String[] args) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/submit", ex -> {
			String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			synchronized (uploaded) { uploaded.add(body); }
			Integer status = answers.poll();
			int code = status == null ? 200 : status;
			byte[] out = (code == 200 ? "{\"ok\":true,\"verification\":\"pending\"}" : "{\"error\":\"x\"}").getBytes(StandardCharsets.UTF_8);
			ex.sendResponseHeaders(code, out.length);
			ex.getResponseBody().write(out);
			ex.close();
		});
		server.createContext("/stats", ex -> {
			statsAsked.incrementAndGet();
			ex.sendResponseHeaders(statsAnswer, -1);
			ex.close();
		});
		server.start();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();

		// 1) A game the server keeps failing on (5xx) doesn't hold up the games after it; a refused one is set aside.
		Path dir = Files.createTempDirectory("sbs");
		ApiClient api = client(dir, base);
		save(dir, "a", "b", "c", "d");
		answers.clear(); answers.addAll(List.of(500, 200, 422, 200));
		api.uploadPending();
		check("5xx game stays queued, others go up", pending(dir), "[a]");
		check("refused game set aside", Files.exists(dir.resolve("rejected-c.json")), true);
		check("uploads tried", count(), 4);

		// 2) Server down: at most 3 tries per round, everything stays queued.
		clear(); save(dir, "e", "f", "g", "h");
		answers.clear(); answers.addAll(List.of(500, 503, 502, 500, 500, 500));
		api.uploadPending();
		check("server down: 3 tries then wait", count(), 3);
		check("server down: nothing lost", pending(dir), "[a, e, f, g, h]");

		// 3) Rate limited: stop right away.
		clear(); answers.clear(); answers.addAll(List.of(429));
		api.uploadPending();
		check("rate limited: one try", count(), 1);

		// 4) Everything fine again: the whole queue goes up.
		clear(); answers.clear();
		api.uploadPending();
		check("back up: queue empty", pending(dir), "[]");
		check("back up: 5 uploaded", count(), 5);

		// 5) Login no longer valid: stop, forget the login (the mod logs in again by itself).
		clear(); save(dir, "i"); Files.writeString(dir.resolve("auth.json"), "{}");
		answers.clear(); answers.addAll(List.of(401));
		api.uploadPending();
		check("401: game kept", pending(dir), "[i]");
		check("401: login forgotten", api.linkState() + " auth file=" + Files.exists(dir.resolve("auth.json")), "NOT_LINKED auth file=false");

		// 6) A refused game whose rejected- copy already exists (e.g. uploaded twice) still leaves the queue.
		Path dir2 = Files.createTempDirectory("sbs");
		ApiClient api2 = client(dir2, base);
		save(dir2, "j");
		Files.writeString(dir2.resolve("rejected-j.json"), "old");
		clear(); answers.clear(); answers.addAll(List.of(409));
		api2.uploadPending();
		check("refused twice: queue empty", pending(dir2), "[]");

		// 7) A finished game is on disk at once (Minecraft may be closing), and never half-written.
		Path dir3 = Files.createTempDirectory("sbs");
		ApiClient api3 = client(dir3, base);
		api3.savePending("k", "{\"x\":1}");
		check("saved right away", pending(dir3) + " " + Files.readString(dir3.resolve("pending/k.json")), "[k] {\"x\":1}");

		// 8) The backend's answer reaches the listener, with the time the upload was sent.
		List<String> heard = new ArrayList<>();
		long before = System.currentTimeMillis();
		api3.setOnUploaded((id, answer, askedAt) -> heard.add(id + " " + answer.get("ok") + " " + (askedAt >= before && askedAt <= System.currentTimeMillis())));
		clear(); answers.clear();
		api3.uploadPending();
		check("listener called", heard, "[k true true]");

		// 9) The menu asks for stats every frame: a failing server must only be asked now and then.
		for (int i = 0; i < 60; i++) { api3.requestStatsIfStale(); Thread.sleep(10); }
		check("stats: one request while the server fails", statsAsked.get() + " " + api3.statsError(), "1 Couldn't load stats (500)");

		// 10) The stats page notices an expired login too, so the mod logs in again.
		statsAnswer = 401;
		ApiClient api4 = client(Files.createTempDirectory("sbs"), base);
		api4.requestStatsIfStale();
		for (int i = 0; i < 200 && api4.statsError().isEmpty(); i++) Thread.sleep(10);
		check("stats 401: log in again", api4.needsLink(System.currentTimeMillis()) + " " + api4.statsError(), "true Login expired: rejoin MCC Island");

		server.stop(0);
		System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
		System.exit(fails == 0 ? 0 : 1);
	}

	static ApiClient client(Path dir, String base) throws Exception {
		ApiClient api = new ApiClient(dir, "test", base, 0);
		Field token = ApiClient.class.getDeclaredField("token");
		token.setAccessible(true);
		token.set(api, "a".repeat(64));
		return api;
	}

	static void save(Path dir, String... names) throws Exception {
		for (String n : names) Files.writeString(dir.resolve("pending").resolve(n + ".json"), "{\"clientGameId\":\"" + n + "\"}");
	}

	static String pending(Path dir) throws Exception {
		try (var s = Files.list(dir.resolve("pending"))) {
			return s.map(p -> p.getFileName().toString().replace(".json", "")).sorted().toList().toString();
		}
	}

	static int count() { synchronized (uploaded) { return uploaded.size(); } }
	static void clear() { synchronized (uploaded) { uploaded.clear(); } }
}
