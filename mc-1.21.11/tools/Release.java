import java.io.ByteArrayInputStream;
import java.io.Console;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Publishes SkyBattle Stats updates for the in-game updater. Run it from the skybattle-stats folder
 * (Java 25, no build needed):
 *
 *   java tools/Release.java keygen                   once: makes your release key (back it up!)
 *   java tools/Release.java publish -m "What's new"  signs build/libs/skybattlestats-mcMINECRAFT-VERSION.jar and uploads it
 *   java tools/Release.java publish --check          same checks (also on the server), but doesn't publish
 *   java tools/Release.java list                     shows the published versions
 *   java tools/Release.java yank 1.4.1               hides a version from the updater (unyank brings it back)
 *
 * The private key stays in ~/.config/skybattlestats-release/ and is never uploaded. Every copy of the
 * mod has the public key built in and only installs updates signed with the private key.
 */
public class Release {
	static final String BASE_URL = "https://ujwxdmqrzhphysyerpgb.supabase.co/functions/v1/skybattle-api";
	static final String KEY_RESOURCE = "skybattlestats-update-key.txt";
	static final String MOD_ID = "skybattlestats";

	public static void main(String[] args) throws Exception {
		if (args.length == 0) {
			usage();
			return;
		}
		List<String> rest = new ArrayList<>(List.of(args).subList(1, args.length));
		try {
			switch (args[0]) {
				case "keygen" -> keygen(rest.contains("--force"));
				case "publish" -> publish(rest);
				case "list" -> printResponse(admin("{\"action\":\"list_releases\"}"));
				case "yank", "unyank" -> {
					if (rest.isEmpty()) throw new Fail("Which version? e.g. java tools/Release.java " + args[0] + " 1.4.1");
					printResponse(admin("{\"action\":\"yank_release\",\"version\":" + json(rest.get(0)) + ",\"yanked\":"
							+ args[0].equals("yank") + "}"));
				}
				default -> usage();
			}
		} catch (Fail f) {
			System.err.println("\n" + f.getMessage());
			System.exit(1);
		}
	}

	static void usage() {
		System.out.println("""
				SkyBattle Stats release tool (run from the skybattle-stats folder):
				  java tools/Release.java keygen                    make your release key (once)
				  java tools/Release.java publish -m "What's new"   upload the jar you just built
				  java tools/Release.java publish --check           check everything without publishing
				  java tools/Release.java list                      show published versions
				  java tools/Release.java yank 1.4.1                hide a version from the updater
				  java tools/Release.java unyank 1.4.1              show it again""");
	}

	static final class Fail extends Exception {
		Fail(String message) {
			super(message);
		}
	}

	// ------------------------------------------------------------------ paths

	static Path keyDir() {
		String xdg = System.getenv("XDG_CONFIG_HOME");
		Path base = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".config");
		return base.resolve("skybattlestats-release");
	}

	static Path privateKeyFile() { return keyDir().resolve("signing-key.txt"); }
	static Path publicKeyBackup() { return keyDir().resolve("signing-key.pub.txt"); }
	static Path tokenFile() { return keyDir().resolve("admin-token.txt"); }

	/** The mod folder (the one with gradle.properties), from the skybattle-stats folder or the mod folder. */
	static Path modDir() throws Fail {
		for (Path p : List.of(Path.of("mod"), Path.of("."), Path.of("..", "mod"))) {
			if (Files.isRegularFile(p.resolve("gradle.properties")) && Files.isDirectory(p.resolve("src"))) return p.toAbsolutePath().normalize();
		}
		throw new Fail("Run this from the skybattle-stats folder (the one with mod/ and tools/ in it).");
	}

	static Path projectKeyFile(Path mod) {
		return mod.resolve("src/client/resources/" + KEY_RESOURCE);
	}

	// ------------------------------------------------------------------ keygen

	static void keygen(boolean force) throws Exception {
		Path mod = modDir();
		Path target = projectKeyFile(mod);
		if (Files.exists(privateKeyFile()) && !force) {
			// Already have a key: just make sure the project has its public half (e.g. after unzipping a new version).
			String pub = readKeyText(publicKeyBackup());
			writePublicKey(target, pub);
			System.out.println("You already have a release key. Put its public half in " + target + ".");
			System.out.println("(Use --force only if you lost the old key: friends would then have to install the next version by hand.)");
			return;
		}
		KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
		String priv = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
		String pub = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
		Files.createDirectories(keyDir());
		writeSecret(privateKeyFile(), "# SkyBattle Stats release signing key (PRIVATE). Never share this file.\n" + priv + "\n");
		Files.writeString(publicKeyBackup(), "# SkyBattle Stats release key (public half)\n" + pub + "\n");
		writePublicKey(target, pub);
		System.out.println("Made a new release key.");
		System.out.println("  Private key: " + privateKeyFile() + "  <- back this up somewhere safe, never share it");
		System.out.println("  Public key:  " + target + "  (built into the mod)");
		System.out.println("Now build the mod (cd mod && ./gradlew build). Copies built from now on can update themselves.");
	}

	static void writePublicKey(Path target, String pub) throws IOException {
		Files.createDirectories(target.getParent());
		Files.writeString(target, "# SkyBattle Stats update key (public). Made by tools/Release.java keygen; safe to share.\n"
				+ "# The mod only installs updates signed with the matching private key.\n" + pub + "\n");
	}

	static void writeSecret(Path file, String text) throws IOException {
		Files.writeString(file, text);
		try {
			Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
		} catch (UnsupportedOperationException ignored) {
			// Windows
		}
	}

	static String readKeyText(Path file) throws IOException, Fail {
		if (!Files.isRegularFile(file)) throw new Fail("Missing " + file + ". Run: java tools/Release.java keygen");
		StringBuilder b = new StringBuilder();
		for (String line : Files.readAllLines(file)) {
			line = line.trim();
			if (!line.isEmpty() && !line.startsWith("#")) b.append(line);
		}
		return b.toString();
	}

	static PrivateKey privateKey() throws Exception {
		byte[] der = Base64.getDecoder().decode(readKeyText(privateKeyFile()));
		return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der));
	}

	static PublicKey publicKey(String b64) throws Exception {
		return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(b64)));
	}

	// ------------------------------------------------------------------ publish

	/** Must match ReleaseSigning in the mod and the backend exactly. */
	static String message(String version, String mcVersion, String sha256) {
		return "skybattlestats-release\n" + version + "\n" + mcVersion + "\n" + sha256;
	}

	static void publish(List<String> args) throws Exception {
		String changelog = null;
		Path dryRun = null;
		boolean checkOnly = false;
		for (int i = 0; i < args.size(); i++) {
			switch (args.get(i)) {
				case "-m", "--changelog" -> changelog = i + 1 < args.size() ? args.get(++i) : "";
				case "--dry-run" -> dryRun = Path.of(args.get(++i));
				case "--check" -> checkOnly = true;
				default -> throw new Fail("Unknown option " + args.get(i));
			}
		}
		Path mod = modDir();
		Properties props = new Properties();
		try (var in = Files.newInputStream(mod.resolve("gradle.properties"))) {
			props.load(in);
		}
		String version = props.getProperty("version", "").trim();
		String mcVersion = props.getProperty("minecraft_version", "").trim();
		if (!version.matches("\\d{1,4}\\.\\d{1,4}\\.\\d{1,4}")) throw new Fail("gradle.properties version must look like 1.4.1 (it's \"" + version + "\").");
		Path jarFile = mod.resolve("build/libs/" + MOD_ID + "-mc" + mcVersion + "-" + version + ".jar");
		if (!Files.isRegularFile(jarFile)) {
			throw new Fail("No " + jarFile.getFileName() + " yet. Raise version= in mod/gradle.properties, then: cd mod && ./gradlew build");
		}
		byte[] jar = Files.readAllBytes(jarFile);

		// The jar must be what it says it is, and carry our public key (so it can check the update after it).
		String modJson = readEntry(jar, "fabric.mod.json");
		if (modJson == null) throw new Fail(jarFile + " has no fabric.mod.json.");
		if (!MOD_ID.equals(jsonString(modJson, "id")) || !version.equals(jsonString(modJson, "version"))) {
			throw new Fail(jarFile.getFileName() + " says it's " + jsonString(modJson, "id") + " " + jsonString(modJson, "version")
					+ ", not " + MOD_ID + " " + version + ". Rebuild it.");
		}
		String ourPub = readKeyText(publicKeyBackup());
		String jarKey = readEntry(jar, KEY_RESOURCE);
		if (jarKey == null) throw new Fail("This jar has no update key inside. Run java tools/Release.java keygen, then rebuild.");
		String jarPub = jarKey.lines().map(String::trim).filter(l -> !l.isEmpty() && !l.startsWith("#")).reduce("", String::concat);
		if (!jarPub.equals(ourPub)) {
			throw new Fail("The update key inside this jar isn't yours. Run java tools/Release.java keygen (without --force), then rebuild.");
		}

		String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
		String msg = message(version, mcVersion, sha256);
		Signature s = Signature.getInstance("Ed25519");
		s.initSign(privateKey());
		s.update(msg.getBytes(StandardCharsets.UTF_8));
		byte[] sigBytes = s.sign();
		Signature v = Signature.getInstance("Ed25519");
		v.initVerify(publicKey(ourPub));
		v.update(msg.getBytes(StandardCharsets.UTF_8));
		if (!v.verify(sigBytes)) throw new Fail("Your private and public key don't match. Did signing-key.txt change?");
		String signature = Base64.getEncoder().encodeToString(sigBytes);

		if (changelog == null && checkOnly) changelog = "";
		if (changelog == null) {
			Console c = System.console();
			changelog = c == null ? "" : c.readLine("What's new in %s? (one line, Enter to skip): ", version);
			if (changelog == null) changelog = "";
		}
		changelog = changelog.trim();
		if (changelog.length() > 2000) changelog = changelog.substring(0, 2000);

		String body = "{\"action\":\"publish_release\",\"version\":" + json(version) + ",\"mcVersion\":" + json(mcVersion)
				+ ",\"sha256\":" + json(sha256) + ",\"signature\":" + json(signature) + ",\"publicKey\":" + json(ourPub)
				+ ",\"changelog\":" + json(changelog) + (checkOnly ? ",\"dryRun\":true" : "") + ",\"jarBase64\":" + json(Base64.getEncoder().encodeToString(jar)) + "}";
		System.out.println("Signed " + jarFile.getFileName() + " (" + jar.length + " bytes, Minecraft " + mcVersion + ", sha256 " + sha256.substring(0, 12) + "...)");
		if (dryRun != null) {
			Files.writeString(dryRun, body);
			System.out.println("Dry run: wrote the upload to " + dryRun + " instead of sending it.");
			return;
		}
		HttpResponse<String> res = admin(body);
		if (res.statusCode() == 200 && checkOnly) {
			System.out.println("Check passed: " + version + " can be published (nothing was uploaded).");
			return;
		}
		if (res.statusCode() == 200) {
			System.out.println("Published " + version + ". Players get the update prompt the next time they start Minecraft.");
			return;
		}
		String err = jsonString(res.body(), "error");
		throw new Fail("Upload failed (HTTP " + res.statusCode() + "): " + switch (err == null ? "" : err) {
			case "version_exists" -> version + " is already published. Raise version= in mod/gradle.properties and rebuild.";
			case "not_newer" -> version + " isn't newer than " + jsonString(res.body(), "latest") + ". Raise version= and rebuild.";
			case "signed_with_a_different_key" -> "this isn't the key earlier releases were signed with.";
			case "forbidden" -> "wrong admin token. Fix " + tokenFile() + " (or delete it to be asked again).";
			default -> res.body();
		});
	}

	// ------------------------------------------------------------------ backend

	static HttpResponse<String> admin(String body) throws Exception {
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
		HttpRequest req = HttpRequest.newBuilder(URI.create(BASE_URL + "/admin"))
				.header("Content-Type", "application/json")
				.header("X-Admin-Token", adminToken())
				.timeout(Duration.ofMinutes(2))
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
		return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
	}

	static String adminToken() throws Exception {
		String env = System.getenv("SKB_ADMIN_TOKEN");
		if (env != null && !env.isBlank()) return env.trim();
		if (Files.isRegularFile(tokenFile())) return Files.readString(tokenFile()).trim();
		Console c = System.console();
		if (c == null) throw new Fail("Put your admin token in " + tokenFile() + " (see README, \"Updates\").");
		System.out.println("Your admin token is in Supabase: SQL Editor -> select value from app_config where key = 'admin_token';");
		char[] t = c.readPassword("Admin token: ");
		String token = t == null ? "" : new String(t).trim();
		if (!token.matches("[0-9a-f]{16,128}")) throw new Fail("That doesn't look like the admin token.");
		Files.createDirectories(keyDir());
		writeSecret(tokenFile(), token + "\n");
		System.out.println("Saved it to " + tokenFile() + ".");
		return token;
	}

	static void printResponse(HttpResponse<String> res) {
		System.out.println("HTTP " + res.statusCode());
		System.out.println(res.body().replace("},{", "},\n {"));
	}

	// ------------------------------------------------------------------ small helpers

	static String readEntry(byte[] jar, String name) throws IOException {
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
			ZipEntry e;
			while ((e = zip.getNextEntry()) != null) {
				if (e.getName().equals(name)) return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
			}
		}
		return null;
	}

	/** The first "key": "value" string in a JSON text (enough for fabric.mod.json and our error replies). */
	static String jsonString(String json, String key) {
		Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
		return m.find() ? m.group(1) : null;
	}

	static String json(String s) {
		StringBuilder b = new StringBuilder("\"");
		for (char ch : s.toCharArray()) {
			switch (ch) {
				case '"' -> b.append("\\\"");
				case '\\' -> b.append("\\\\");
				case '\n' -> b.append("\\n");
				case '\r' -> b.append("\\r");
				case '\t' -> b.append("\\t");
				default -> {
					if (ch < 0x20) b.append(String.format("\\u%04x", (int) ch));
					else b.append(ch);
				}
			}
		}
		return b.append('"').toString();
	}
}
