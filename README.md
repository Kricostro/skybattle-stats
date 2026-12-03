# SkyBattle Stats

A Fabric client mod for **Minecraft 26.2** that tracks your **Sky Battle** stats on **MCC Island**. Every game is
tracked from the chat automatically. Press **J** to open the menu.

## Features

- Kills, deaths, K/D, wins, assists, kills per game, best game, average survival time
- Kill types: melee, ranged, explosive, void and other (spleef, cleansing orb, …)
- Your last games: who you killed and how, who killed you, your team's placement, how long you lived
- This session, Daily, Monthly and Lifetime stats, separately for Public, Plobby and Mini Sky Battle
- Games played in a party are tagged
- `/skb <player>`: anyone's lifetime Sky Battle stats (Tab suggests the players in your lobby)
- Dying or leaving in the first 30 seconds of a public game doesn't count against you
- Updates itself from Modrinth

## Install

Put the mod jar and **Fabric API** for 26.2 in the `mods` folder of a Fabric 26.2 instance (Lunar Client works),
then join MCC Island. For Lifetime stats and the best party detection, turn on the **Statistics** and **Social**
API settings in MCC Island's settings.

## What it connects to

The mod only reads chat while you're on MCC Island; chat on other servers is ignored.

- **SkyBattle Stats server** (`ApiClient.java`): uploads each finished Sky Battle game and loads your
  Daily / Monthly stats and `/skb` lookups. Turn uploads off with `"uploadEnabled": false` in
  `config/skybattlestats/settings.json`.
- **Mojang's session server**: proves which account you are, the same way joining a server does. The mod never
  sees your password, and your login token is only ever sent to Mojang.
- **Modrinth**: checks for and downloads updates (`Updater.java`). Turn the check off with
  `"checkForUpdates": false` in the same file. A download is only installed if its size, SHA-512 and version
  match what Modrinth lists.

## Build it yourself

Needs Java 25.

```bash
java tools/Release.java keygen   # only once; makes the key file the build expects
cd mod
./gradlew build
```

The mod is `mod/build/libs/skybattlestats-<version>.jar` (not the `-sources` jar).

## License

MIT, see [LICENSE](LICENSE).
