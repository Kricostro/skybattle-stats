# SkyBattle Stats

## Download for your Minecraft version

| Minecraft version | Download the mod | You also need |
|---|---|---|
| **26.3** | [**⬇ Download for 26.3**](https://github.com/Kricostro/skybattle-stats/releases/download/1.8.6/skybattlestats-mc26.3-1.8.6.jar) | [Fabric API for 26.3](https://modrinth.com/mod/fabric-api/versions?g=26.3&l=fabric) |
| **26.2** | [**⬇ Download for 26.2**](https://github.com/Kricostro/skybattle-stats/releases/download/1.8.6/skybattlestats-mc26.2-1.8.6.jar) | [Fabric API for 26.2](https://modrinth.com/mod/fabric-api/versions?g=26.2&l=fabric) |
| **26.1**, 26.1.1, 26.1.2 | [**⬇ Download for 26.1**](https://github.com/Kricostro/skybattle-stats/releases/download/1.8.6/skybattlestats-mc26.1-1.8.6.jar) | [Fabric API for 26.1.2](https://modrinth.com/mod/fabric-api/versions?g=26.1.2&l=fabric) |
| **1.21.11** | [**⬇ Download for 1.21.11**](https://github.com/Kricostro/skybattle-stats/releases/download/1.8.6/skybattlestats-mc1.21.11-1.8.6.jar) | [Fabric API for 1.21.11](https://modrinth.com/mod/fabric-api/versions?g=1.21.11&l=fabric) |

Current version: **1.8.6** ([all versions and what's new](https://github.com/Kricostro/skybattle-stats/releases))

> **Updating from 1.8.4 or older?** Those versions can't find new updates any more. Download the new file once and
> delete the old one. After that the mod updates itself.

A Fabric client mod that tracks your **Sky Battle** stats on **MCC Island**. Every game is tracked from the chat
automatically. Press **J** to open the menu.

## Install

1. Install [Fabric](https://fabricmc.net/use/installer/) for your Minecraft version. (Lunar Client works too: turn on Fabric there.)
2. Put the mod and **Fabric API** in the `mods` folder. Delete any older `skybattlestats` file.
3. Start the game and join MCC Island. Press **J** to see your stats.

For Lifetime stats and the best party detection, turn on the **Statistics** and **Social** API settings in MCC
Island's settings.

When there's a new version, you get a chat message with an **[Update]** button. Click it, and the update is
installed when you close Minecraft.

## Features

- Kills, deaths, K/D, wins, assists, kills per game, best game, average survival time
- Kill types: melee, ranged, explosive, void and other (spleef, cleansing orb, lava, …)
- Your last games: who you killed and how, who killed you, your team's placement, how long you lived
- This session, Daily, Monthly and Lifetime stats, separately for Public, Plobby and Mini Sky Battle
- Games played in a party are tagged
- `/skb <player>`: anyone's lifetime Sky Battle stats (Tab suggests the players in your lobby)
- Dying or leaving in the first 30 seconds of a public game doesn't count against you
- Updates itself from GitHub

## What it connects to

The mod only reads chat while you're on MCC Island; chat on other servers is ignored.

- **SkyBattle Stats server** (`ApiClient.java`): uploads each finished Sky Battle game and loads your
  Daily / Monthly stats and `/skb` lookups. Turn uploads off with `"uploadEnabled": false` in
  `config/skybattlestats/settings.json`.
- **Mojang's session server**: proves which account you are, the same way joining a server does. The mod never
  sees your password, and your login token is only ever sent to Mojang.
- **GitHub**: checks this page's releases for updates and downloads them (`Updater.java`). Turn the check off with
  `"checkForUpdates": false` in the same file. A download is only installed if its size, SHA-256 and version
  match what GitHub lists.

## Build it yourself

The code is in [`source`](source), with a folder for each Minecraft version: [`mc-26.3`](source/mc-26.3), [`mc-26.2`](source/mc-26.2), [`mc-26.1`](source/mc-26.1) and
[`mc-1.21.11`](source/mc-1.21.11). You need Java 25 (Java 21 or newer for 1.21.11).

```bash
cd source/mc-26.2
java tools/Release.java keygen   # only once per folder; makes the key file the build expects
cd mod
./gradlew build
```

The mod is `mod/build/libs/skybattlestats-mc26.2-<version>.jar` (not the `-sources` file).

## License

MIT, see [LICENSE](LICENSE).
