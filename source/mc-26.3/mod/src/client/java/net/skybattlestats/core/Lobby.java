package net.skybattlestats.core;

/** Which stats a game counts in. Each one is shown separately in the menu (the Public / Plobby / Mini button). */
public enum Lobby {
	/** Regular Sky Battle from the public queues (solo or with a party). */
	PUBLIC("Public"),
	/** A private lobby. */
	PLOBBY("Plobby"),
	/** Mini Sky Battle (16 players) from the public queues. */
	MINI("Mini");

	public final String label;

	Lobby(String label) {
		this.label = label;
	}

	/** The next option when the menu button is clicked: Public, Plobby, Mini, back to Public. */
	public Lobby next() {
		return values()[(ordinal() + 1) % values().length];
	}
}
