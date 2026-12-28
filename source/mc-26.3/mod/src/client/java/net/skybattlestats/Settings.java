package net.skybattlestats;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** config/skybattlestats/settings.json */
public final class Settings {
	public boolean uploadEnabled = true;
	/** Look for a new version of the mod when the game starts. */
	public boolean checkForUpdates = true;

	private final Path file;

	private Settings(Path file) {
		this.file = file;
	}

	public static Settings load(Path dir) {
		Settings s = new Settings(dir.resolve("settings.json"));
		try {
			if (Files.exists(s.file)) {
				JsonObject o = JsonParser.parseString(Files.readString(s.file, StandardCharsets.UTF_8)).getAsJsonObject();
				if (o.has("uploadEnabled")) s.uploadEnabled = o.get("uploadEnabled").getAsBoolean();
				if (o.has("checkForUpdates")) s.checkForUpdates = o.get("checkForUpdates").getAsBoolean();
				else s.save(); // add the new setting to older files
			} else {
				s.save();
			}
		} catch (Exception ignored) {
			// keep defaults
		}
		return s;
	}

	public void save() {
		JsonObject o = new JsonObject();
		o.addProperty("uploadEnabled", uploadEnabled);
		o.addProperty("checkForUpdates", checkForUpdates);
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, o.toString(), StandardCharsets.UTF_8);
		} catch (IOException ignored) {
			// not critical
		}
	}
}
