package net.skybattlestats.ui;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.skybattlestats.SkyBattleStatsClient;
import net.skybattlestats.core.Anim;
import net.skybattlestats.core.GameRecord;
import net.skybattlestats.core.KillCategory;
import net.skybattlestats.core.Lobby;
import net.skybattlestats.core.StatsView;
import net.skybattlestats.net.ApiClient;
import net.skybattlestats.net.RemoteStats;
import net.skybattlestats.update.Updater;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The menu opened with the keybind (default J), and by /skb &lt;player&gt;.
 * <p>
 * Left: a card with the player's 3D model (turns towards the mouse, crouches while Shift is held,
 * swings on a left click), their name, K/D and a few extra lines. Right: stat tiles, kill types and
 * the last games. Top right: Public / Plobby / Mini and the period dropdown (This session / Daily / Monthly /
 * Lifetime). /skb only shows that player's lifetime stats and has no controls.
 * <p>
 * Clicking a game in "Last games" shows its details (kills, death, team placement, time lived, game
 * length, assists); "◀ Back" or Esc goes back. All times are UTC; days start at the 10:00 UTC reset.
 */
public final class StatsScreen extends Screen {
	// Colours (ARGB)
	private static final int GOLD = 0xFFFFC94A;
	private static final int WHITE = 0xFFFFFFFF;
	private static final int GRAY = 0xFFA9A4BA;
	private static final int DARK_GRAY = 0xFF6F6A80;
	private static final int GREEN = 0xFF6BE675;
	private static final int ORANGE = 0xFFFFAA44;
	private static final int AQUA = 0xFF6FE3F0;
	private static final int RED = 0xFFFF6B6B;
	private static final int PANEL_TOP = 0xF21A1528;
	private static final int PANEL_BOTTOM = 0xF20D0B15;
	private static final int HEADER_TOP = 0xFF33285A;
	private static final int HEADER_BOTTOM = 0xFF1F1838;
	private static final int ACCENT_LINE = 0xA0FFC94A;
	private static final int BORDER = 0xFF3D3358;
	private static final int CARD_TOP = 0xFF2A2142;
	private static final int CARD_BOTTOM = 0xFF120F1D;
	private static final int TILE = 0x1FFFFFFF;
	private static final int TILE_HOVER = 0x38FFFFFF;
	private static final int BAR_BG = 0x26FFFFFF;
	private static final int SHADOW = 0x55000000;
	/** Melee, ranged, explosive, void, other. */
	private static final int[] TYPE_COLORS = {0xFFFF6B6B, 0xFF6FB8FF, 0xFFFFA43C, 0xFFB57BFF, 0xFF9AA0B5};
	private static final KillCategory[] TYPES = {KillCategory.MELEE, KillCategory.RANGED, KillCategory.EXPLOSIVE, KillCategory.VOID, KillCategory.OTHER};
	/** Lifetime (MCC Island's numbers) has no void count: Other covers everything else. */
	private static final KillCategory[] OFFICIAL_TYPES = {KillCategory.MELEE, KillCategory.RANGED, KillCategory.EXPLOSIVE, KillCategory.OTHER};
	private static final String DASH = "—";

	private enum Period {
		SESSION("This session"), DAILY("Daily"), MONTHLY("Monthly"), LIFETIME("Lifetime");
		final String label;
		Period(String label) { this.label = label; }
	}

	// Remembered while the game is open.
	private static Period period = Period.SESSION;
	private static Lobby lobbyMode = Lobby.PUBLIC;
	private static boolean otherExpanded;
	private static ItemStack[] icons;

	// Layout (set in init)
	private int px, py, pw, ph;
	private int cardX, cardY, cardW, cardBottom;
	private int rx, rw;

	private Button uploadButton, periodButton, modeButton, updateButton;
	private final List<Button> periodOptions = new ArrayList<>();
	private boolean dropdownOpen;

	/** Non-null when this screen shows another player's lifetime stats (/skb). */
	private final ApiClient.LookupState lookup;
	private Period shownPeriod;
	private boolean shownPlobby;
	private boolean shownMini;
	private static final Logger LOG = LoggerFactory.getLogger("SkyBattleStats");
	private boolean failed; // something went wrong while drawing: the menu closes instead of crashing the game

	// The 3D player
	private PlayerPreview preview;
	private boolean skinRequested;
	private volatile GameProfile foundProfile;
	private volatile boolean skinFailed;

	// The "Other" row is clickable (shows its breakdown); remembered from the last frame.
	private int otherX0, otherY0, otherX1, otherY1;
	private boolean otherClickable;
	private int lastMouseX, lastMouseY;

	// "Last games": clickable rows, and the game whose details are open (null = normal view).
	private record GameRow(int x0, int y0, int x1, int y1, StatsView.RecentGame game) {}
	private final List<GameRow> gameRows = new ArrayList<>();
	private StatsView.RecentGame selectedGame;
	private int backX0, backY0, backX1, backY1;

	// Small animations: hover fades, bars that grow, a ring around what you click, views that slide in.
	private static final int A_TILES = 0, A_ROWS = 8, A_OTHER = 16, A_BACK = 17, A_BARS = 18, A_DROPDOWN = 23, A_SLOTS = 24;
	private static final int OPEN_MS = 180, SWITCH_MS = 170, CLICK_MS = 280, SLIDE = 8;
	private final Anim anim = new Anim(A_SLOTS);
	private long frameNanos, openedAt, switchedAt, otherToggledAt, clickedAt;
	private int slideFrom; // where the right side slides in from: 1 = right (a game's details), -1 = left (back), 0 = only fades
	private int clickX, clickY, clickW, clickH;
	private Period drawnPeriod;
	private Lobby drawnLobby;
	private StatsView.RecentGame drawnGame;

	private static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);
	private static final DateTimeFormatter UTC_DAY = DateTimeFormatter.ofPattern("dd/MM").withZone(ZoneOffset.UTC);
	private static final DateTimeFormatter UTC_FULL = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(ZoneOffset.UTC);

	public StatsScreen() {
		this(null);
	}

	public StatsScreen(ApiClient.LookupState lookup) {
		super(Component.literal("SkyBattle Stats"));
		this.lookup = lookup;
	}

	@Override
	protected void init() {
		periodOptions.clear();
		dropdownOpen = false;
		pw = Math.min(480, this.width - 12);
		ph = Math.min(lookup != null ? 254 : 288, this.height - 12); // /skb has less to show
		px = (this.width - pw) / 2;
		py = (this.height - ph) / 2;
		cardW = pw >= 440 ? 122 : 108;
		cardX = px + 8;
		cardY = py + 30;
		cardBottom = py + ph - 44;
		rx = cardX + cardW + 10;
		rw = px + pw - 8 - rx;
		if (preview == null && lookup == null) preview = PlayerPreview.ofLocalPlayer();

		int buttonY = py + ph - 24;
		this.addRenderableWidget(Button.builder(Component.literal("Close"), b -> {
					selectedGame = null;
					this.onClose();
				})
				.pos(px + pw - 88, buttonY)
				.size(80, 18)
				.build());
		if (lookup != null) return; // /skb: lifetime only, nothing to change

		uploadButton = this.addRenderableWidget(Button.builder(Component.literal(""), b -> {
					var settings = SkyBattleStatsClient.settings();
					settings.uploadEnabled = !settings.uploadEnabled;
					settings.save();
				})
				.pos(cardX, buttonY)
				.size(cardW, 18)
				.build());
		// Only shown when there's an update (see updateButtonState).
		updateButton = this.addRenderableWidget(Button.builder(Component.literal(""), b -> {
					Updater u = SkyBattleStatsClient.get().updater();
					String reply = u.userRequestedUpdate();
					if (this.minecraft != null && this.minecraft.player != null) {
						this.minecraft.player.displayClientMessage(Component.literal("[SkyBattle Stats] " + reply), false);
					}
				})
				.pos(px + pw - 220, buttonY)
				.size(128, 18)
				.build());
		updateButton.visible = false;

		// Top right, in the header: [Public/Plobby/Mini] [This session ▼]
		int periodW = 96, modeW = 58, controlsY = py + 3;
		int periodX = px + pw - periodW - 6;
		modeButton = this.addRenderableWidget(Button.builder(Component.literal(""), b -> {
					lobbyMode = lobbyMode.next();
					selectedGame = null;
				})
				.pos(periodX - modeW - 4, controlsY)
				.size(modeW, 16)
				.build());
		periodButton = this.addRenderableWidget(Button.builder(Component.literal(""), b -> setDropdown(!dropdownOpen))
				.pos(periodX, controlsY)
				.size(periodW, 16)
				.build());
		// Dropdown options (added last so they're drawn on top of everything else).
		int optionY = controlsY + 17;
		for (Period p : Period.values()) {
			Button option = this.addRenderableWidget(Button.builder(Component.literal(p.label), b -> {
						period = p;
						selectedGame = null;
						setDropdown(false);
					})
					.pos(periodX, optionY)
					.size(periodW, 16)
					.build());
			option.visible = false;
			periodOptions.add(option);
			optionY += 16;
		}
	}

	private void setDropdown(boolean open) {
		if (open && !dropdownOpen) anim.reset(A_DROPDOWN, A_DROPDOWN + 1);
		dropdownOpen = open;
		for (Button b : periodOptions) b.visible = open;
	}

	/** The options unfold from under the button. */
	private void unfoldDropdown() {
		if (!dropdownOpen) return;
		float open = anim.glide(A_DROPDOWN, 1f);
		int top = periodButton.getY() + 17;
		for (int i = 0; i < periodOptions.size(); i++) periodOptions.get(i).setY(top + Math.round(i * 16 * open));
	}

	private boolean overDropdown(int mouseX, int mouseY) {
		if (!dropdownOpen) return false;
		for (Button b : periodOptions) if (b.isMouseOver(mouseX, mouseY)) return true;
		return false;
	}

	/** A short ring around what was just clicked. */
	private void clicked(int x0, int y0, int x1, int y1) {
		clickedAt = System.nanoTime();
		clickX = x0;
		clickY = y0;
		clickW = x1 - x0;
		clickH = y1 - y0;
	}

	private void ringAroundClickedButton(double mouseX, double mouseY) {
		for (var child : children()) {
			if (!(child instanceof Button b) || !b.visible || !b.active || !b.isMouseOver(mouseX, mouseY)) continue;
			Button shown = periodOptions.contains(b) ? periodButton : b; // an option disappears when it's clicked
			clicked(shown.getX(), shown.getY(), shown.getX() + shown.getWidth(), shown.getY() + shown.getHeight());
		}
	}

	// ------------------------------------------------------------------ input

	@Override
	public boolean mouseClicked(MouseButtonEvent click, boolean doubled) {
		try {
			return handleClick(click, doubled);
		} catch (Throwable t) {
			fail(t);
			return true;
		}
	}

	private boolean handleClick(MouseButtonEvent click, boolean doubled) {
		if (click.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			if (preview != null) preview.swing();
			int mx = lastMouseX, my = lastMouseY;
			if (selectedGame != null) {
				if (mx >= backX0 && mx < backX1 && my >= backY0 && my < backY1) {
					selectedGame = null;
					return true;
				}
			} else {
				if (otherClickable && mx >= otherX0 && mx < otherX1 && my >= otherY0 && my < otherY1) {
					otherExpanded = !otherExpanded;
					otherToggledAt = System.nanoTime();
					clicked(otherX0, otherY0, otherX1, otherY1);
					return true;
				}
				for (GameRow row : gameRows) {
					if (mx >= row.x0() && mx < row.x1() && my >= row.y0() && my < row.y1()) {
						selectedGame = row.game();
						setDropdown(false);
						return true;
					}
				}
			}
			ringAroundClickedButton(click.x(), click.y());
		}
		boolean handled = super.mouseClicked(click, doubled);
		if (!handled && dropdownOpen) setDropdown(false); // click outside closes the dropdown
		return handled;
	}

	/** Esc leaves a game's details first, then closes the menu. */
	@Override
	public void onClose() {
		if (selectedGame != null) {
			selectedGame = null;
			return;
		}
		super.onClose();
	}

	/** Shift (either one) or whatever key sneaking is bound to. Read directly, since menus get no key states. */
	private boolean shiftHeld() {
		Minecraft mc = this.minecraft;
		if (mc == null) return false;
		try {
			var window = mc.getWindow();
			if (InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT) || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT)) {
				return true;
			}
			InputConstants.Key sneak = KeyBindingHelper.getBoundKeyOf(mc.options.keyShift);
			return sneak.getType() == InputConstants.Type.KEYSYM && sneak.getValue() >= 0 && InputConstants.isKeyDown(window, sneak.getValue());
		} catch (Throwable t) {
			return false;
		}
	}

	// ------------------------------------------------------------------ drawing

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
		if (failed) return;
		try {
			drawMenu(g, mouseX, mouseY, delta);
		} catch (Throwable t) {
			fail(t);
		}
	}

	/**
	 * Something unexpected went wrong in the menu: log it and close the menu (on the next tick, outside drawing)
	 * instead of letting the error crash the game.
	 */
	private void fail(Throwable t) {
		if (failed) return;
		failed = true;
		LOG.error("SkyBattle Stats menu failed, closing it", t);
		Minecraft mc = this.minecraft;
		if (mc == null) return;
		// Handed to the game from another thread, so it always runs after this frame, never in the middle of it.
		java.util.concurrent.CompletableFuture.runAsync(() -> mc.execute(() -> {
			selectedGame = null;
			onClose();
			if (mc.player != null) {
				mc.player.displayClientMessage(Component.literal("[SkyBattle Stats] The menu hit an error and was closed. Your stats are safe."), false);
			}
		}));
	}

	private void drawMenu(GuiGraphics g, int mouseX, int mouseY, float delta) {
		lastMouseX = mouseX;
		lastMouseY = mouseY;
		frameNanos = System.nanoTime();
		anim.frame(frameNanos);
		if (openedAt == 0) openedAt = frameNanos;
		SkyBattleStatsClient mod = SkyBattleStatsClient.get();
		ApiClient api = mod.api();
		long now = System.currentTimeMillis();
		GameRecord current = mod.tracker().current();

		// Pick the numbers to show.
		StatsView view;
		String source;
		int sourceColor = DARK_GRAY;
		String playerName = this.minecraft != null ? this.minecraft.getUser().getName() : "";
		shownPeriod = lookup != null ? Period.LIFETIME : period;
		shownPlobby = lookup == null && lobbyMode == Lobby.PLOBBY;
		shownMini = lookup == null && lobbyMode == Lobby.MINI;
		if (lookup != null) {
			RemoteStats.Lookup res = lookup.result;
			playerName = res != null && !res.username().isEmpty() ? res.username() : lookup.requestedName;
			view = res == null ? null : res.lifetime();
			if (lookup.loading) {
				source = "Loading…";
			} else if (!lookup.error.isEmpty()) {
				source = lookup.error;
				sourceColor = ORANGE;
			} else if (res == null || !res.found()) {
				source = playerName + " has never played on MCC Island";
				sourceColor = ORANGE;
			} else if (view == null) {
				source = playerName + " has their Statistics API setting turned off";
				sourceColor = ORANGE;
			} else {
				source = "All time";
			}
			requestSkin(res, playerName);
		} else if (period == Period.SESSION) {
			view = mod.session().view(lobbyMode, current, now);
			if (current != null && current.ignored()) {
				source = "In Sky Battle Solo · not tracked";
				sourceColor = DARK_GRAY;
			} else if (current != null) {
				source = "In a " + (current.mini() ? "Mini Sky Battle" : "Sky Battle") + " game"
						+ (current.plobby() ? " (plobby)" : "") + ": " + current.kills.size()
						+ (current.kills.size() == 1 ? " kill" : " kills") + (current.inParty && !current.plobby() ? " (party)" : "");
				sourceColor = GREEN;
			} else {
				source = mod.onIsland() ? "This session · since you opened the game" : "This session · not connected to MCC Island";
			}
		} else {
			api.requestStatsIfStale();
			RemoteStats rs = api.remoteStats();
			view = rs == null ? null : switch (period) {
				case DAILY -> pick(rs.dailyPublic, rs.dailyPlobby, rs.dailyMini);
				case MONTHLY -> pick(rs.monthlyPublic, rs.monthlyPlobby, rs.monthlyMini);
				default -> pick(rs.lifetimePublic, rs.lifetimePlobby, rs.lifetimeMini);
			};
			if (rs == null) {
				source = api.statsLoading() ? "Loading…" : (api.statsError().isEmpty() ? "Loading…" : api.statsError());
				sourceColor = api.statsLoading() ? DARK_GRAY : ORANGE;
			} else if (view == null) {
				source = "Turn on the Statistics API setting in MCC Island to see lifetime stats";
				sourceColor = ORANGE;
			} else if (period == Period.LIFETIME) {
				source = "All time";
			} else {
				String when = period == Period.DAILY ? "Today · since the 10:00 UTC reset" : "This month · since the 1st, 10:00 UTC";
				source = when + (api.statsLoading() ? " · updating…" : "");
			}
		}

		// Button labels (before they're drawn).
		if (lookup == null) {
			modeButton.setMessage(Component.literal(lobbyMode.label));
			periodButton.setMessage(Component.literal(period.label + (dropdownOpen ? " ▲" : " ▼")));
			uploadButton.setMessage(Component.literal("Uploads: " + (SkyBattleStatsClient.settings().uploadEnabled ? "ON" : "OFF")));
			updateButtonState(mod.updater());
			unfoldDropdown();
		}
		if (preview != null) preview.setCrouching(shiftHeld());

		// Panel and header
		g.fillGradient(px, py, px + pw, py + ph, PANEL_TOP, PANEL_BOTTOM);
		g.fillGradient(px, py, px + pw, py + 22, HEADER_TOP, HEADER_BOTTOM);
		g.fill(px, py + 22, px + pw, py + 23, ACCENT_LINE);
		outline(g, px, py, pw, ph, BORDER);
		g.drawString(this.font, bold("SKYBATTLE STATS"), px + 10, py + 7, GOLD, true);
		if (lookup != null) textRight(g, Component.literal("Lifetime · MCC Island"), px + pw - 10, py + 7, GRAY);

		drawCard(g, view, mod, now, playerName, mouseX, mouseY);
		gameRows.clear();
		otherClickable = false;
		noteSwitch();
		float shown = Anim.progress(switchedAt, frameNanos, SWITCH_MS);
		boolean covered = overDropdown(mouseX, mouseY); // nothing under the open dropdown lights up
		int hoverX = covered ? -1 : mouseX, hoverY = covered ? -1 : mouseY;
		g.pose().pushMatrix();
		try {
			g.pose().translate(slideFrom * SLIDE * (1f - shown), 0f);
			if (selectedGame != null && lookup == null) {
				drawGameDetails(g, selectedGame, hoverX, hoverY); // instead of the tiles and lists
			} else {
				text(g, ellipsize(source, rw), rx, py + 29, sourceColor);
				if (view != null) {
					int tilesBottom = drawTiles(g, view, hoverX, hoverY);
					drawLowerSection(g, view, tilesBottom + 8, hoverX, hoverY);
				}
			}
		} finally {
			g.pose().popMatrix();
		}
		cover(g, rx - 9, py + 24, px + pw - 1, cardBottom + 2, shown);
		if (lookup == null) text(g, ellipsize(uploadStatus(api), pw - 16), cardX, py + ph - 37, DARK_GRAY);

		super.render(g, mouseX, mouseY, delta); // buttons, with the dropdown on top

		float ring = Anim.progress(clickedAt, frameNanos, CLICK_MS);
		if (ring < 1f) {
			int grow = Math.round(2 * ring);
			g.fill(clickX, clickY, clickX + clickW, clickY + clickH, Anim.fade(TILE_HOVER, 1f - ring));
			outline(g, clickX - grow, clickY - grow, clickW + 2 * grow, clickH + 2 * grow, Anim.fade(GOLD, 1f - ring));
		}
		cover(g, px, py, px + pw, py + ph, Anim.progress(openedAt, frameNanos, OPEN_MS));
	}

	/** Remembers when the right side starts showing something else, and which way it slides in. */
	private void noteSwitch() {
		StatsView.RecentGame game = lookup == null ? selectedGame : null;
		if (drawnPeriod != null && (drawnPeriod != shownPeriod || drawnLobby != lobbyMode || drawnGame != game)) {
			switchedAt = frameNanos;
			slideFrom = drawnGame == game ? 0 : game != null ? 1 : -1;
			anim.reset(A_TILES, A_BACK + 1); // hover highlights belong to the old view
		}
		drawnPeriod = shownPeriod;
		drawnLobby = lobbyMode;
		drawnGame = game;
	}

	/** Fades something in: the panel's own colour on top of it, getting more see-through (1 = fully shown). */
	private static void cover(GuiGraphics g, int x0, int y0, int x1, int y1, float shown) {
		if (shown < 1f) g.fillGradient(x0, y0, x1, y1, Anim.fade(PANEL_TOP, 1f - shown), Anim.fade(PANEL_BOTTOM, 1f - shown));
	}

	/** Starts loading the looked-up player's skin once we know who it is. */
	private void requestSkin(RemoteStats.Lookup res, String name) {
		if (preview == null && foundProfile != null) preview = PlayerPreview.of(foundProfile);
		if (skinRequested || lookup.loading) return;
		skinRequested = true;
		UUID uuid = res != null ? res.uuid() : null;
		if (uuid == null && !name.matches("[A-Za-z0-9_]{1,16}")) {
			skinFailed = true;
			return;
		}
		try {
			PlayerPreview.lookup(uuid, name).whenComplete((profile, error) -> {
				if (profile != null) foundProfile = profile;
				else skinFailed = true;
			});
		} catch (Throwable t) {
			skinFailed = true;
		}
	}

	// ------------------------------------------------------------------ left: player card

	private void drawCard(GuiGraphics g, StatsView v, SkyBattleStatsClient mod, long now, String name, int mouseX, int mouseY) {
		int cx = cardX + cardW / 2;
		g.fillGradient(cardX, cardY, cardX + cardW, cardBottom, CARD_TOP, CARD_BOTTOM);
		outline(g, cardX, cardY, cardW, cardBottom - cardY, BORDER);

		Component nameText = bold(ellipsizeBold(name, cardW - 10));
		g.drawString(this.font, nameText, cx - this.font.width(nameText) / 2, cardY + 6, WHITE, true);

		// Extra lines at the bottom of the card, then the big K/D above them.
		List<Line> lines = cardLines(v, mod, now);
		int lineY = cardBottom - 5 - lines.size() * 10;
		for (Line line : lines) {
			Component c = Component.literal(ellipsize(line.text(), cardW - 10));
			g.drawString(this.font, c, cx - this.font.width(c) / 2, lineY, line.color(), false);
			lineY += 10;
		}
		int heroY = cardBottom - 5 - lines.size() * 10 - 30;
		Double kd = v == null ? null : v.kdr();
		Component kdLabel = Component.literal("K/D");
		g.drawString(this.font, kdLabel, cx - this.font.width(kdLabel) / 2, heroY, GRAY, false);
		bigText(g, bold(dec(kd)), cx, heroY + 10, kd == null ? DARK_GRAY : GOLD, 2.0f);

		// The model, centred in the space that's left.
		int top = cardY + 18, bottom = heroY - 4;
		int size = Math.max(18, Math.min(80, (bottom - top) * 10 / 19));
		int centerY = (top + bottom) / 2;
		int feetY = centerY + size * 31 / 32;
		if (feetY + 3 < bottom) {
			g.fill(cx - size / 2, feetY - 1, cx + size / 2, feetY + 2, SHADOW);
			g.fill(cx - size / 3, feetY - 2, cx + size / 3, feetY + 3, SHADOW);
		}
		if (preview != null) {
			preview.draw(g, cardX + 2, top, cardX + cardW - 2, bottom, size, mouseX, mouseY);
		} else if (skinFailed) {
			bigText(g, bold("?"), cx, centerY - 8, DARK_GRAY, 2.0f);
		} else {
			Component c = Component.literal("Loading…");
			g.drawString(this.font, c, cx - this.font.width(c) / 2, centerY - 4, DARK_GRAY, false);
		}
	}

	private record Line(String text, int color) {}

	/** The numbers for the selected Public / Plobby / Mini option. */
	private static StatsView pick(StatsView publicView, StatsView plobbyView, StatsView miniView) {
		return switch (lobbyMode) {
			case PLOBBY -> plobbyView;
			case MINI -> miniView;
			default -> publicView;
		};
	}

	/** Up to three short lines under the K/D: party and play time. */
	private List<Line> cardLines(StatsView v, SkyBattleStatsClient mod, long now) {
		List<Line> out = new ArrayList<>();
		if (lookup != null || v == null) return out;
		if (shownPeriod == Period.SESSION && !shownPlobby) {
			var party = mod.party();
			List<String> members = party.members();
			if (party.inParty()) out.add(new Line(members.isEmpty() ? "In a party" : "Party: " + String.join(", ", members), AQUA));
			else out.add(new Line("Playing solo", GRAY));
		}
		if (shownPeriod == Period.SESSION) out.add(new Line("On MCCI " + duration(mod.session().islandMillis(now)), GRAY));
		if (v.playMillis != null) out.add(new Line("Sky Battle " + duration(v.playMillis), GRAY));
		if (v.partyKills != null && !shownPlobby && out.size() < 3) out.add(new Line(v.partyKills + " kills in a party", AQUA));
		return out.size() > 3 ? out.subList(0, 3) : out;
	}

	// ------------------------------------------------------------------ right: tiles

	private record Tile(String label, String value, int color) {}

	/** Draws the 2 x 4 stat tiles and returns where they end. */
	private int drawTiles(GuiGraphics g, StatsView v, int mouseX, int mouseY) {
		Double winRate = v.winRate();
		boolean hasBest = v.bestGame != null, hasSurvival = v.avgSurvivedSeconds != null;
		String winText = n(v.wins) + (winRate != null && hasBest ? String.format(Locale.ROOT, " · %.0f%%", winRate * 100) : "");
		Tile[] tiles = {
				new Tile("Games", n(v.games), WHITE),
				new Tile("Wins", winText, GREEN),
				new Tile("Kills", n(v.kills), WHITE),
				new Tile("Deaths", n(v.deaths), RED),
				new Tile("Kills / game", dec(v.killsPerGame()), WHITE),
				new Tile("Assists", n(v.assists), WHITE),
				// Lifetime has no best game / survival time: show win rate and games survived instead.
				hasBest ? new Tile("Best game", v.bestGame + (v.bestGame == 1 ? " kill" : " kills"), GOLD)
						: new Tile("Win rate", winRate == null ? DASH : String.format(Locale.ROOT, "%.1f%%", winRate * 100), GOLD),
				hasSurvival ? new Tile("Avg. survival", duration(v.avgSurvivedSeconds * 1000L), WHITE)
						: new Tile("Survived", v.games == null || v.deaths == null ? DASH : n(Math.max(0, v.games - v.deaths)), WHITE),
		};
		int gap = 4, tileH = 27, top = py + 41;
		int tileW = (rw - 3 * gap) / 4;
		for (int i = 0; i < tiles.length; i++) {
			drawTile(g, i, tiles[i], rx + (i % 4) * (tileW + gap), top + (i / 4) * (tileH + gap), tileW, tileH, mouseX, mouseY);
		}
		return top + 2 * tileH + gap;
	}

	private void drawTile(GuiGraphics g, int slot, Tile tile, int tx, int ty, int tileW, int tileH, int mouseX, int mouseY) {
		boolean hover = mouseX >= tx && mouseX < tx + tileW && mouseY >= ty && mouseY < ty + tileH;
		float lit = anim.glide(A_TILES + slot, hover ? 1f : 0f);
		g.fill(tx, ty, tx + tileW, ty + tileH, Anim.mix(TILE, TILE_HOVER, lit));
		g.fill(tx, ty, tx + 2, ty + tileH, Anim.mix(ACCENT_LINE, GOLD, lit));
		text(g, ellipsize(tile.label(), tileW - 8), tx + 6, ty + 4, GRAY);
		String value = tile.value();
		g.drawString(this.font, bold(ellipsizeBold(value, tileW - 8)), tx + 6, ty + 15, DASH.equals(value) ? DARK_GRAY : tile.color(), true);
	}

	// ------------------------------------------------------------------ right: kill types + last games

	private void drawLowerSection(GuiGraphics g, StatsView v, int top, int mouseX, int mouseY) {
		boolean showDetails = otherExpanded && v.otherDetails != null;
		boolean twoColumns = v.recent != null || showDetails;
		int kw = twoColumns ? Math.max(120, Math.min(rw * 56 / 100, rw - 148)) : rw; // room for "lived (party)"
		int bottom = cardBottom;

		g.drawString(this.font, bold("KILL TYPES"), rx, top, GOLD, false);
		KillCategory[] types = v.official ? OFFICIAL_TYPES : TYPES;
		int max = 1;
		for (KillCategory c : types) {
			Integer count = v.typeCount(c);
			if (count != null) max = Math.max(max, count);
		}
		int y = top + 13;
		int row = Math.max(13, Math.min(17, (bottom - y) / types.length)); // more space between rows on big screens
		otherClickable = false;
		for (KillCategory c : types) {
			int i = c.ordinal(); // icon and colour
			Integer count = v.typeCount(c);
			boolean isOther = c == KillCategory.OTHER;
			if (isOther) {
				otherX0 = rx - 2;
				otherY0 = y - 3;
				otherX1 = rx + kw + 2;
				otherY1 = y + row - 3;
				otherClickable = count != null && v.otherDetails != null;
				boolean hover = otherClickable && mouseX >= otherX0 && mouseX < otherX1 && mouseY >= otherY0 && mouseY < otherY1;
				float lit = anim.glide(A_OTHER, hover ? 1f : 0f);
				int base = otherClickable && showDetails ? TILE : Anim.fade(TILE, 0f);
				if (otherClickable) g.fill(otherX0, otherY0, otherX1, otherY1, Anim.mix(base, TILE_HOVER, lit));
			}
			item(g, i, rx, y - 2);
			String label = isOther && otherClickable ? c.label + (showDetails ? " ◀" : " ▶") : c.label;
			text(g, label, rx + 15, y + 1, isOther && otherClickable ? WHITE : GRAY);
			int barX0 = rx + 15 + 58, barX1 = rx + kw - 42;
			if (barX1 - barX0 >= 12) {
				g.fill(barX0, y + 3, barX1, y + 7, BAR_BG);
				float length = anim.glide(A_BARS + i, count == null ? 0f : (float) count / max);
				if (count != null && count > 0) {
					int fill = Math.max(2, Math.round((barX1 - barX0) * length));
					g.fill(barX0, y + 3, barX0 + fill, y + 7, TYPE_COLORS[i]);
				}
			}
			textRight(g, Component.literal(count == null ? DASH : String.format(Locale.ROOT, "%,d", count)), rx + kw, y + 1,
					count == null ? DARK_GRAY : WHITE);
			y += row;
		}
		if (!twoColumns) return;

		int cx = rx + kw + 12, cw = rx + rw - cx;
		if (cw < 40) return;
		drawRightColumn(g, v, showDetails, cx, cw, top, bottom, mouseX, mouseY);
		cover(g, cx - 4, top - 2, rx + rw + 4, bottom + 2, Anim.progress(otherToggledAt, frameNanos, SWITCH_MS));
	}

	/** What "Other" kills were, or the last games. */
	private void drawRightColumn(GuiGraphics g, StatsView v, boolean showDetails, int cx, int cw, int top, int bottom, int mouseX, int mouseY) {
		if (showDetails) {
			g.drawString(this.font, bold("OTHER KILLS"), cx, top, GOLD, false);
			int ry = top + 13;
			boolean any = false;
			for (String d : KillCategory.OTHER_DETAILS) {
				int count = v.otherDetails.getOrDefault(d, 0);
				if (count == 0 || ry + 10 > bottom) continue;
				any = true;
				text(g, ellipsize(KillCategory.detailLabel(d), cw - 26), cx, ry, GRAY);
				textRight(g, Component.literal(String.valueOf(count)), cx + cw, ry, WHITE);
				ry += 11;
			}
			for (Map.Entry<String, Integer> e : v.otherDetails.entrySet()) { // anything new the mod doesn't know yet
				if (Arrays.asList(KillCategory.OTHER_DETAILS).contains(e.getKey()) || e.getValue() == 0 || ry + 10 > bottom) continue;
				any = true;
				text(g, ellipsize(e.getKey(), cw - 26), cx, ry, GRAY);
				textRight(g, Component.literal(String.valueOf(e.getValue())), cx + cw, ry, WHITE);
				ry += 11;
			}
			if (!any) text(g, "None yet", cx, ry, DARK_GRAY);
			return;
		}

		g.drawString(this.font, bold("LAST GAMES"), cx, top, GOLD, false);
		textRight(g, Component.literal("UTC"), cx + cw, top, DARK_GRAY);
		int ry = top + 13;
		boolean shortDate = shownPeriod == Period.SESSION || shownPeriod == Period.DAILY;
		boolean anyHovered = false;
		for (StatsView.RecentGame game : v.recent) {
			if (ry + 10 > bottom) break;
			int x0 = cx - 3, y0 = ry - 2, x1 = cx + cw + 2, y1 = ry + 9;
			boolean hover = mouseX >= x0 && mouseX < x1 && mouseY >= y0 && mouseY < y1;
			anyHovered |= hover;
			float lit = gameRows.size() < A_OTHER - A_ROWS ? anim.glide(A_ROWS + gameRows.size(), hover ? 1f : 0f) : hover ? 1f : 0f;
			if (lit > 0f) g.fill(x0, y0, x1, y1, Anim.fade(TILE_HOVER, lit));
			gameRows.add(new GameRow(x0, y0, x1, y1, game));
			String when = (shortDate ? UTC_TIME : UTC_DAY).format(Instant.ofEpochMilli(game.startedAt()));
			int x = cx;
			x = segment(g, when, x, ry, DARK_GRAY, cx + cw);
			x = segment(g, game.kills() + (game.kills() == 1 ? " kill" : " kills"), x + 5, ry, WHITE, cx + cw);
			x = segment(g, outcome(game), x + 5, ry, outcomeColor(game), cx + cw);
			if (game.inParty() && !shownPlobby) segment(g, "(party)", x + 4, ry, AQUA, cx + cw);
			ry += 11;
		}
		if (v.recent.isEmpty()) text(g, "No games yet", cx, ry, DARK_GRAY);
		if (anyHovered) g.setTooltipForNextFrame(this.font, Component.literal("Click for details"), mouseX, mouseY);
	}

	/** "lived", "died" or "left" (left before the game ended without dying). */
	private static String outcome(StatsView.RecentGame game) {
		return game.died() ? "died" : game.leftEarly() ? "left" : "lived";
	}

	private static int outcomeColor(StatsView.RecentGame game) {
		return game.died() ? RED : game.leftEarly() ? GRAY : GREEN;
	}

	// ------------------------------------------------------------------ one game's details

	private void drawGameDetails(GuiGraphics g, StatsView.RecentGame game, int mouseX, int mouseY) {
		// "◀ Back" on the left, when the game was played (UTC) on the right
		String back = "◀ Back";
		int backW = this.font.width(Component.literal(back));
		backX0 = rx - 3;
		backY0 = py + 26;
		backX1 = rx + backW + 3;
		backY1 = py + 39;
		boolean backHover = mouseX >= backX0 && mouseX < backX1 && mouseY >= backY0 && mouseY < backY1;
		float lit = anim.glide(A_BACK, backHover ? 1f : 0f);
		if (lit > 0f) g.fill(backX0, backY0, backX1, backY1, Anim.fade(TILE_HOVER, lit));
		text(g, back, rx, py + 29, Anim.mix(WHITE, GOLD, lit));
		String when = UTC_FULL.format(Instant.ofEpochMilli(game.startedAt())) + " UTC"
				+ (game.inParty() && !shownPlobby ? " · (party)" : "") + (shownPlobby ? " · plobby" : "") + (shownMini ? " · mini" : "");
		textRight(g, Component.literal(ellipsize(when, rw - backW - 12)), rx + rw, py + 29, GRAY);

		// Result, team placement, time lived, game length ("—" if you left before the game ended)
		String result = outcome(game);
		String team = game.placement() != null ? ordinal(game.placement()) : game.teamsOutlived() != null ? "Out" : DASH;
		Tile[] tiles = {
				new Tile("Result", Character.toUpperCase(result.charAt(0)) + result.substring(1), outcomeColor(game)),
				new Tile("Placement", team, game.won() ? GOLD : WHITE),
				new Tile("Time lived", game.survivedSeconds() == null ? DASH : duration(game.survivedSeconds() * 1000L), WHITE),
				new Tile("Game length", game.gameSeconds() == null ? DASH : duration(game.gameSeconds() * 1000L), WHITE),
		};
		int gap = 4, tileH = 27, top = py + 41;
		int tileW = (rw - 3 * gap) / 4;
		for (int i = 0; i < tiles.length; i++) drawTile(g, i, tiles[i], rx + i * (tileW + gap), top, tileW, tileH, mouseX, mouseY);
		int y = top + tileH + 9;

		// How you died
		Component deathTitle = bold("DEATH");
		g.drawString(this.font, deathTitle, rx, y, GOLD, false);
		int dx = rx + this.font.width(deathTitle) + 8, maxX = rx + rw;
		StatsView.DeathInfo d = game.death();
		if (game.died() && d != null && d.killer() != null) {
			dx = segment(g, "Killed by", dx, y, GRAY, maxX);
			dx = segment(g, d.killer(), dx + 4, y, RED, maxX);
			segment(g, "· " + KillCategory.howLabel(d.category(), d.detail()), dx + 4, y, GRAY, maxX);
		} else if (game.died()) {
			segment(g, d == null ? "Died" : "Died · " + KillCategory.howLabel(d.category(), d.detail()), dx, y, RED, maxX);
		} else if (game.leftEarly()) {
			segment(g, "You left before the end", dx, y, GRAY, maxX);
		} else {
			segment(g, "You survived", dx, y, GREEN, maxX);
		}
		y += 14;

		// Kills: who and how (icon, plus the type when there's room; hover for it), and assists
		Component killsTitle = bold("KILLS");
		g.drawString(this.font, killsTitle, rx, y, GOLD, false);
		text(g, String.valueOf(game.kills()), rx + this.font.width(killsTitle) + 5, y, WHITE);
		textRight(g, Component.literal("Assists: " + (game.assists() == null ? DASH : String.valueOf(game.assists()))), rx + rw, y, GRAY);
		y += 13;
		List<StatsView.KillInfo> kills = game.killList();
		if (kills.isEmpty()) {
			text(g, game.kills() > 0 ? "No details saved for these kills" : "No kills this game", rx, y, DARK_GRAY);
			return;
		}
		int colGap = 10, colW = (rw - colGap) / 2, rowH = 11;
		int rows = Math.max(1, (cardBottom - y) / rowH);
		int slots = rows * 2;
		String hoverHow = null;
		for (int i = 0; i < kills.size() && i < slots; i++) {
			int kx = rx + (i / rows) * (colW + colGap), ky = y + (i % rows) * rowH;
			if (i == slots - 1 && kills.size() > slots) {
				text(g, "+" + (kills.size() - i) + " more", kx + 15, ky, DARK_GRAY);
				break;
			}
			StatsView.KillInfo k = kills.get(i);
			String how = KillCategory.howLabel(k.category(), k.detail());
			item(g, KillCategory.byId(k.category()).ordinal(), kx, ky - 2);
			int nameEnd = segment(g, k.victim() == null ? "?" : k.victim(), kx + 15, ky, WHITE, kx + colW);
			int howW = this.font.width(Component.literal(how));
			if (nameEnd + 6 + howW <= kx + colW) textRight(g, Component.literal(how), kx + colW, ky, DARK_GRAY);
			if (mouseX >= kx && mouseX < kx + colW && mouseY >= ky - 2 && mouseY < ky + rowH - 2) hoverHow = how;
		}
		if (hoverHow != null) g.setTooltipForNextFrame(this.font, Component.literal(hoverHow), mouseX, mouseY);
	}

	/** Draws one piece of a line if it fits before maxX; returns where it ends. */
	private int segment(GuiGraphics g, String s, int x, int y, int color, int maxX) {
		int w = this.font.width(Component.literal(s));
		if (x + w > maxX) return maxX;
		text(g, s, x, y, color);
		return x + w;
	}

	/** The small item icon for a kill type (sword, bow, TNT, ender pearl, snowball). */
	private void item(GuiGraphics g, int type, int x, int y) {
		try {
			if (icons == null) {
				icons = new ItemStack[]{new ItemStack(Items.IRON_SWORD), new ItemStack(Items.BOW), new ItemStack(Items.TNT),
						new ItemStack(Items.ENDER_PEARL), new ItemStack(Items.SNOWBALL)};
			}
			g.pose().pushMatrix();
			try {
				g.pose().translate(x, y);
				g.pose().scale(0.75f, 0.75f);
				g.renderItem(icons[type], 0, 0);
			} finally {
				g.pose().popMatrix();
			}
		} catch (Throwable t) {
			g.fill(x + 2, y + 3, x + 10, y + 11, TYPE_COLORS[type]); // a coloured square instead
		}
	}

	private void updateButtonState(Updater u) {
		Updater.Release latest = u.latest(), staged = u.staged();
		String label = switch (u.state()) {
			case AVAILABLE -> latest != null ? "Update to " + latest.version() : null;
			case DOWNLOADING -> "Downloading… " + u.progress() + "%";
			case READY -> staged != null ? "Restart to update" : null;
			case FAILED -> latest != null ? "Retry update" : null;
			case MANUAL -> "Update: see chat";
			default -> null;
		};
		updateButton.visible = label != null;
		updateButton.active = u.state() == Updater.State.AVAILABLE || u.state() == Updater.State.FAILED || u.state() == Updater.State.MANUAL;
		if (label != null) updateButton.setMessage(Component.literal(label));
	}

	// ------------------------------------------------------------------ text helpers


	/** A 1-pixel frame around (x, y, w, h). */
	private static void outline(GuiGraphics g, int x, int y, int w, int h, int color) {
		g.fill(x, y, x + w, y + 1, color);
		g.fill(x, y + h - 1, x + w, y + h, color);
		g.fill(x, y + 1, x + 1, y + h - 1, color);
		g.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
	}

	private static Component bold(String s) {
		return Component.literal(s).withStyle(ChatFormatting.BOLD);
	}

	private void text(GuiGraphics g, String s, int x, int y, int color) {
		g.drawString(this.font, Component.literal(s), x, y, color, false);
	}

	private void textRight(GuiGraphics g, Component c, int rightX, int y, int color) {
		g.drawString(this.font, c, rightX - this.font.width(c), y, color, false);
	}

	/** Text drawn bigger (scaled), centred on centerX. */
	private void bigText(GuiGraphics g, Component c, int centerX, int y, int color, float scale) {
		int w = this.font.width(c);
		g.pose().pushMatrix();
		try {
			g.pose().translate(centerX - w * scale / 2f, y);
			g.pose().scale(scale, scale);
			g.drawString(this.font, c, 0, 0, color, true);
		} finally {
			g.pose().popMatrix();
		}
	}

	private String ellipsize(String s, int maxWidth) {
		if (this.font.width(Component.literal(s)) <= maxWidth) return s;
		String t = s;
		while (t.length() > 1 && this.font.width(Component.literal(t + "…")) > maxWidth) t = t.substring(0, t.length() - 1);
		return t + "…";
	}

	private String ellipsizeBold(String s, int maxWidth) {
		if (this.font.width(bold(s)) <= maxWidth) return s;
		String t = s;
		while (t.length() > 1 && this.font.width(bold(t + "…")) > maxWidth) t = t.substring(0, t.length() - 1);
		return t + "…";
	}

	private static String n(Integer v) {
		return v == null ? DASH : String.format(Locale.ROOT, "%,d", v);
	}

	private static String dec(Double v) {
		return v == null ? DASH : String.format(Locale.ROOT, "%.2f", v);
	}

	private static String uploadStatus(ApiClient api) {
		if (!SkyBattleStatsClient.settings().uploadEnabled) return "Uploads are off: new games aren't sent.";
		int waiting = api.pendingCount();
		String tail = " · " + api.uploadedThisSession() + " sent" + (waiting > 0 ? " · " + waiting + " waiting" : "");
		return switch (api.linkState()) {
			case LINKED -> "Uploading as " + api.linkedName() + tail
					+ (api.lastUploadError().isEmpty() ? "" : " · " + api.lastUploadError());
			case LINKING -> "Linking your account…";
			case FAILED -> "Couldn't link account (" + api.linkError() + ")";
			case NOT_LINKED -> "Account links when you join MCC Island" + (waiting > 0 ? " · " + waiting + " waiting" : "");
		};
	}

	static String duration(long ms) {
		long totalSeconds = ms / 1000;
		long h = totalSeconds / 3600, m = (totalSeconds % 3600) / 60, sec = totalSeconds % 60;
		if (h > 0) return h + "h " + m + "m";
		if (m > 0) return m + "m " + sec + "s";
		return sec + "s";
	}

	static String ordinal(int n) {
		int mod100 = n % 100;
		String suffix = (mod100 >= 11 && mod100 <= 13) ? "th" : switch (n % 10) {
			case 1 -> "st";
			case 2 -> "nd";
			case 3 -> "rd";
			default -> "th";
		};
		return n + suffix;
	}
}
