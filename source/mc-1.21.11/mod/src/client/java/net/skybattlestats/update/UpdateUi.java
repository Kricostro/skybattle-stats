package net.skybattlestats.update;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Asks the player about updates:
 * on the title screen with a popup (Update / Later), otherwise with a chat message that has an
 * [Update] button, a few seconds after joining a world. Asked once per launch.
 * <p>
 * There's no update command to type: the [Update] button runs {@link #BUTTON_COMMAND} with a random code that
 * only that button knows, and the command only exists once the button has been shown. Otherwise players update
 * from the mod menu.
 */
public final class UpdateUi {
	private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(8000L);
	private static final int CHAT_DELAY_TICKS = 200; // let the server's join messages go by first
	/** The client command behind the chat [Update] button (not meant to be typed). */
	public static final String BUTTON_COMMAND = "skybattlestats-update";

	private final Updater updater;
	private final String buttonCode = randomCode();
	private volatile boolean buttonShown;
	private boolean asked;
	private boolean welcomed;
	private int ticksInWorld;

	public UpdateUi(Updater updater) {
		this.updater = updater;
	}

	public void tick(Minecraft client) {
		Screen screen = client.screen;
		if (client.player == null) {
			ticksInWorld = 0;
		} else if (screen == null) {
			ticksInWorld++;
		}
		boolean inWorldAWhile = client.player != null && ticksInWorld >= CHAT_DELAY_TICKS;

		if (!asked && updater.state() == Updater.State.AVAILABLE && updater.latest() != null) {
			if (screen instanceof TitleScreen) {
				asked = true;
				client.setScreen(popup(client, screen, updater.latest()));
			} else if (inWorldAWhile) {
				asked = true;
				buttonShown = true;
				client.player.displayClientMessage(chatOffer(updater.latest()), false);
			}
		}

		if (!welcomed && updater.justUpdatedTo() != null && inWorldAWhile) {
			welcomed = true;
			String changes = updater.justUpdatedChangelog();
			client.player.displayClientMessage(prefix().append(Component.literal("Updated to " + updater.justUpdatedTo() + "."
					+ (changes.isBlank() ? "" : " " + changes)).withStyle(ChatFormatting.WHITE)), false);
		}

		Updater.Notice notice;
		while ((notice = updater.pollNotice()) != null) show(client, notice.title(), notice.text());
	}

	/** The chat [Update] button has been shown this launch (so its command is available). */
	public boolean buttonShown() {
		return buttonShown;
	}

	/** The chat [Update] button was clicked. Returns what to tell the player. */
	public String buttonClicked(String code) {
		if (!buttonShown || !buttonCode.equals(code)) return "To update, use the update button in the SkyBattle Stats menu (J).";
		return updater.userRequestedUpdate();
	}

	/** Shows a message as a toast (shortened), and in full in chat when in a world. */
	public static void show(Minecraft client, String title, String text) {
		String shortText = text.length() > 52 ? text.substring(0, 51).trim() + "…" : text;
		SystemToast.add(client.getToastManager(), TOAST, Component.literal("SkyBattle Stats: " + title), Component.literal(shortText));
		if (client.player != null) client.player.displayClientMessage(prefix().append(Component.literal(text).withStyle(ChatFormatting.WHITE)), false);
	}

	private Screen popup(Minecraft client, Screen parent, Updater.Release r) {
		String changes = r.changelog().isBlank() ? "" : "What's new: " + r.changelog() + "\n\n";
		Component message = Component.literal("Version " + r.version() + " is available (you have " + updater.currentVersion() + ").\n\n"
				+ changes + "It downloads in the background and is installed when you close Minecraft.");
		return new ConfirmScreen(accepted -> {
			if (accepted) updater.startDownload();
			client.setScreen(parent);
		}, Component.literal("SkyBattle Stats update"), message, Component.literal("Update"), Component.literal("Later"));
	}

	private MutableComponent chatOffer(Updater.Release r) {
		String hover = (r.changelog().isBlank() ? "" : "What's new: " + r.changelog() + "\n\n")
				+ "Click to download it. It's installed when you close Minecraft.";
		MutableComponent button = Component.literal("[Update]").withStyle(style -> style
				.applyFormat(ChatFormatting.GREEN)
				.withBold(true)
				.withClickEvent(new ClickEvent.RunCommand("/" + BUTTON_COMMAND + " " + buttonCode))
				.withHoverEvent(new HoverEvent.ShowText(Component.literal(hover))));
		return prefix()
				.append(Component.literal("Version " + r.version() + " is available (you have " + updater.currentVersion() + "). ")
						.withStyle(ChatFormatting.WHITE))
				.append(button);
	}

	private static String randomCode() {
		byte[] b = new byte[6];
		new SecureRandom().nextBytes(b);
		return HexFormat.of().formatHex(b);
	}

	private static MutableComponent prefix() {
		return Component.literal("[SkyBattle Stats] ").withStyle(ChatFormatting.GOLD);
	}
}
