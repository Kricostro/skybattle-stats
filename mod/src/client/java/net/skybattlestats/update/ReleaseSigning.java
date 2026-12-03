package net.skybattlestats.update;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Checks that a downloaded update really comes from the mod's admin.
 * <p>
 * (Since 1.8.0 the mod updates from Modrinth and only uses the hash / jar helpers here. The signing part
 * is kept for tools/Release.java, which publishes 1.8.0 once for copies still on 1.4.0 - 1.7.1; those check
 * that the new jar contains the update key, so the build still requires it.)
 * <p>
 * Each release is signed (Ed25519) with a private key that only exists on the admin's PC
 * (tools/Release.java). The matching public key is built into the mod, in {@link #KEY_RESOURCE}.
 * The signature covers the version, the Minecraft version and the jar's SHA-256, so a jar can't be
 * swapped, and an old release can't be passed off as a newer one.
 * <p>
 * The message format must stay exactly the same as in tools/Release.java and the backend.
 */
public final class ReleaseSigning {
	public static final String KEY_RESOURCE = "/skybattlestats-update-key.txt";
	public static final String MOD_ID = "skybattlestats";

	private ReleaseSigning() {}

	public static String message(String version, String mcVersion, String sha256) {
		return "skybattlestats-release\n" + version + "\n" + mcVersion + "\n" + sha256;
	}

	public static String sha256Hex(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	public static String sha512Hex(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(data));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	public static String sha256Hex(Path file) throws IOException {
		return sha256Hex(Files.readAllBytes(file));
	}

	/** The public key built into this copy of the mod, or null if this build has none. */
	public static PublicKey builtInKey() {
		try (InputStream in = ReleaseSigning.class.getResourceAsStream(KEY_RESOURCE)) {
			if (in == null) return null;
			return parsePublicKey(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		} catch (Exception e) {
			return null;
		}
	}

	/** Reads a base64 X.509 (SubjectPublicKeyInfo) Ed25519 key. Lines starting with # are comments. */
	public static PublicKey parsePublicKey(String text) throws Exception {
		StringBuilder b64 = new StringBuilder();
		for (String line : text.split("\\R")) {
			line = line.trim();
			if (!line.isEmpty() && !line.startsWith("#")) b64.append(line);
		}
		byte[] der = Base64.getDecoder().decode(b64.toString());
		return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
	}

	public static boolean verify(PublicKey key, String message, String signatureBase64) {
		try {
			byte[] sig = Base64.getDecoder().decode(signatureBase64);
			if (sig.length != 64) return false;
			Signature v = Signature.getInstance("Ed25519");
			v.initVerify(key);
			v.update(message.getBytes(StandardCharsets.UTF_8));
			return v.verify(sig);
		} catch (Exception e) {
			return false;
		}
	}

	/** True for plain release versions like 1.4.0. */
	public static boolean isVersion(String v) {
		return v != null && v.matches("\\d{1,4}\\.\\d{1,4}\\.\\d{1,4}");
	}

	/**
	 * Compares versions by their numbers (1.10.0 &gt; 1.9.3). Anything after the numbers
	 * (like "+dev" or "-beta") is ignored; missing parts count as 0.
	 */
	public static int compareVersions(String a, String b) {
		int[] x = parts(a), y = parts(b);
		for (int i = 0; i < 3; i++) {
			if (x[i] != y[i]) return Integer.compare(x[i], y[i]);
		}
		return 0;
	}

	private static int[] parts(String v) {
		int[] out = new int[3];
		if (v == null) return out;
		String[] s = v.split("[^0-9.]", 2)[0].split("\\.");
		for (int i = 0; i < 3 && i < s.length; i++) {
			try {
				out[i] = s[i].isEmpty() ? 0 : Integer.parseInt(s[i]);
			} catch (NumberFormatException e) {
				out[i] = 0;
			}
		}
		return out;
	}

	/** The mod id and version written in a jar's fabric.mod.json, or null if it has none. */
	public static String[] readModIdAndVersion(byte[] jar) throws IOException {
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
			ZipEntry e;
			while ((e = zip.getNextEntry()) != null) {
				if (!e.getName().equals("fabric.mod.json")) continue;
				byte[] data = zip.readNBytes(256 * 1024);
				JsonObject o = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
				String id = o.has("id") ? o.get("id").getAsString() : "";
				String version = o.has("version") ? o.get("version").getAsString() : "";
				return new String[]{id, version};
			}
		}
		return null;
	}

	/** Whether the jar contains an update key at all (releases must, so the next update can be checked). */
	public static boolean hasUpdateKey(byte[] jar) throws IOException {
		String name = KEY_RESOURCE.substring(1);
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
			ZipEntry e;
			while ((e = zip.getNextEntry()) != null) {
				if (e.getName().equals(name)) return true;
			}
		}
		return false;
	}
}
