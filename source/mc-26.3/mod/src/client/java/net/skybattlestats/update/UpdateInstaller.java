package net.skybattlestats.update;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.ProcessBuilder.Redirect;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Puts a downloaded (already checked) jar in place of the running one, when the game closes.
 * <p>
 * Linux / macOS: the running jar can be removed while the game is still open (the game keeps reading
 * its own copy), so the swap happens right away as the game closes.
 * <p>
 * Windows doesn't allow removing a file that's in use. There, a tiny helper process (this class's
 * {@link #main}) is started, waits until Minecraft has fully exited, and then does the swap.
 * <p>
 * This class must only use plain Java: the helper runs it without Minecraft or Fabric. Keep the
 * helper's command line the same in future versions.
 */
public final class UpdateInstaller {
	private UpdateInstaller() {}

	/** The running jar couldn't be replaced because it's in use (Windows). */
	public static final class LockedException extends IOException {
		private static final long serialVersionUID = 1L;

		LockedException(Throwable cause) {
			super("the mod file is in use", cause);
		}
	}

	/**
	 * Replaces {@code currentJar} with {@code stagedJar}, saved as {@code skybattlestats-<version>.jar}
	 * in the same folder. The old file is only removed once the new one is safely copied next to it.
	 *
	 * @return where the new jar is now
	 * @throws LockedException if the old jar can't be removed (nothing is changed in that case)
	 */
	public static Path install(Path currentJar, Path stagedJar, String version) throws IOException {
		Path current = currentJar.toAbsolutePath().normalize();
		Path dir = current.getParent();
		Path target = dir.resolve("skybattlestats-" + version + ".jar");
		// Not ending in .jar, so Fabric never loads a half-copied file.
		Path part = dir.resolve("skybattlestats-" + version + ".jar.part");
		boolean sameName = target.equals(current);

		Files.copy(stagedJar, part, StandardCopyOption.REPLACE_EXISTING);
		if (!sameName) {
			try {
				Files.deleteIfExists(current);
			} catch (IOException e) {
				Files.deleteIfExists(part);
				throw new LockedException(e);
			}
		}
		try {
			try {
				Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (IOException e) {
			if (sameName) {
				Files.deleteIfExists(part);
				throw new LockedException(e);
			}
			// The old jar is already gone: make sure the new one ends up there one way or another.
			Files.copy(stagedJar, target, StandardCopyOption.REPLACE_EXISTING);
			Files.deleteIfExists(part);
		}
		return target;
	}

	/**
	 * Starts the helper that finishes the install after Minecraft exits (Windows).
	 * The helper runs from a copy of the current jar, so the copy in the mods folder isn't in use.
	 */
	public static void startHelper(Path currentJar, Path stagedJar, String version, Path workDir) throws IOException {
		Files.createDirectories(workDir);
		Path helperJar = workDir.resolve("installer-helper.jar");
		Files.copy(currentJar, helperJar, StandardCopyOption.REPLACE_EXISTING);
		Path log = workDir.resolve("installer.log");
		List<String> cmd = List.of(javaExecutable(), "-cp", helperJar.toString(), UpdateInstaller.class.getName(),
				"--wait-pid", String.valueOf(ProcessHandle.current().pid()),
				currentJar.toAbsolutePath().toString(), stagedJar.toAbsolutePath().toString(), version, log.toString());
		new ProcessBuilder(cmd)
				.directory(workDir.toFile())
				.redirectErrorStream(true)
				.redirectOutput(Redirect.appendTo(log.toFile()))
				.start();
	}

	static String javaExecutable() {
		Path java = ProcessHandle.current().info().command().map(Path::of)
				.orElse(Path.of(System.getProperty("java.home"), "bin", "java"));
		if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
			Path javaw = java.resolveSibling("javaw.exe"); // no console window
			if (Files.isRegularFile(javaw)) java = javaw;
		}
		return java.toString();
	}

	/** Helper: {@code --wait-pid <pid> <currentJar> <stagedJar> <version> <logFile>} */
	public static void main(String[] args) throws Exception {
		if (args.length != 6 || !args[0].equals("--wait-pid")) {
			System.err.println("usage: --wait-pid <pid> <currentJar> <stagedJar> <version> <logFile>");
			System.exit(2);
		}
		long pid = Long.parseLong(args[1]);
		Path current = Path.of(args[2]), staged = Path.of(args[3]);
		String version = args[4];
		Path log = Path.of(args[5]);
		log(log, "waiting for Minecraft (pid " + pid + ") to close");
		Optional<ProcessHandle> game = ProcessHandle.of(pid);
		if (game.isPresent()) {
			try {
				game.get().onExit().get(30, TimeUnit.MINUTES);
			} catch (Exception e) {
				log(log, "gave up waiting: " + e);
				return;
			}
		}
		// Windows may hold the file a moment longer after the process is gone.
		for (int attempt = 1; attempt <= 60; attempt++) {
			try {
				Path target = install(current, staged, version);
				log(log, "installed " + target);
				return;
			} catch (LockedException e) {
				Thread.sleep(1000);
			} catch (Exception e) {
				log(log, "install failed: " + stackTrace(e));
				return;
			}
		}
		log(log, "install failed: the old mod file stayed in use");
	}

	private static void log(Path file, String message) {
		try {
			Files.writeString(file, LocalDateTime.now() + " " + message + System.lineSeparator(), StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException ignored) {
			// nowhere else to write
		}
	}

	private static String stackTrace(Throwable t) {
		StringWriter w = new StringWriter();
		t.printStackTrace(new PrintWriter(w));
		return w.toString();
	}
}
