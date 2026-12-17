# luna-modsync: keeping players' modpacks in step with the server

Status: built, 2026-12-17; not yet in production. Agreed: releases are full manifests with
patches as the record; releases are signed; Forge 1.20.1 first, for `apocalypssia`; names
`luna-modsync` and `luna-dl`. The pack is third-party, so players add the mod by hand.

What exists: `core/luna-modsync-api` (formats, keys, paths, planner, journal, Patcher, launch
capture, downloader, release builder, server workspace, client orchestration; 12 tests, one of
them end to end against an in-memory host), `forge/luna-modsync` (gate, update screen, authoring
commands), and `~/luna-dl` (store, routes, pages, token and mod-publishing scripts; 15 tests).
Checked on a scratch Forge 1.20.1 server outside the cluster with a local luna-dl: init, import,
publish (Modrinth linked what it knew, the rest uploaded), a second release removing a jar and
adding one from Modrinth, a player directory adopted and then updated through the Patcher, and the
gate in warn and enforce against a client without Forge. Not yet checked: a real Forge client
(the update screen, the restart, the reconnect), the gate through velocity and Ambassador, and
relaunching on Windows.

## What it is

One mod, `lunamodsync`, installed on a modded backend **and** in every player's client, plus
a file host on harbor at `dl.mc.belikhun.dev`.

- The server refuses a client that does not have the mod, and the refusal names a page on
  `dl.mc.belikhun.dev` that gives the player the right jar for their loader and game version.
- A client that has the mod learns the version the server requires, downloads what changed,
  verifies it, closes the game, swaps the files, starts the game again and reconnects.
- An operator or an agent changes the pack on the server (drop a jar into the client tree,
  edit a config, run one command); the server mod turns that into a signed release, uploads
  it, and from then on requires it.

## Game lines

The first target is `apocalypssia` (Forge 47.4.21, 1.20.1, on maynghenhac). The others follow
once it works there:

| Module                    | Folder              | Loader / game         | Serves today               |
| ------------------------- | ------------------- | --------------------- | -------------------------- |
| `luna-modsync-api`        | `core/luna-modsync-api` | none, Java 17     | everything below           |
| `luna-modsync-forge`      | `forge/luna-modsync`    | Forge 47 / 1.20.1  | `apocalypssia` (first)     |
| `luna-modsync-neoforge`   | `neoforge/luna-modsync` | NeoForge 21.1 / 1.21.1 | `create`, `townscape` (later) |
| `luna-modsync-fabric`     | later               | Fabric 1.20-1.21.x    | no modded Fabric server yet |

The Forge module builds like the other `-forge` modules: ModDevGradle legacyforge, mojmap
sources reobfuscated to SRG, with `shadowJar` chained into `obfuscation.reobfuscate` (without
that the jar loads in dev and dies on a real server). `mods.toml`, `mandatory=true`, Java 17.

## Where a player's install starts

Players install the pack (Apocalypssia 4.2.9 today) from their launcher's catalogue: the
CurseForge app, Modrinth App, Prism. That install is the **baseline**, and modsync does not
replace that route. It covers what comes after: the server's own additions and fixes, and keeping
everyone on the same files once the server moves ahead of the published pack.

What follows from that:

- **The first release is the baseline itself.** `modsync import` reads a client install of the
  published pack (its `mods/`, `config/`, `defaultconfigs/`, `kubejs/`, `resourcepacks/`, …), so
  release 1 lists exactly the files the launcher puts down. Its hashes match what players
  already have, so a player who installed the pack and added the mod downloads nothing at all.
  Every later release then downloads only its own changes.
- **The manifest owns the whole pack, not only luna's additions.** A player missing a mod, or
  holding a different version of one, is repaired on the next join, and the server stays the one
  definition of "the right files".
- **Sources for baseline files.** Files Modrinth knows by hash are linked to its CDN. Files from
  CurseForge are stored on `luna-dl`, since CurseForge offers no download for mods that opt out
  of third-party distribution, and a lookup by fingerprint needs an API key on the server.
  Players rarely fetch these, because their launcher already installed them; they are there for
  repairs.
- **The launcher can move files too.** Updating the pack in the CurseForge app rewrites its
  files. modsync puts the server's release back on the next join, which is correct (the server
  decides), but it costs a download and confuses a player who clicked "update". The pack page
  should say: do not update the pack in the launcher; the server updates it for you.
- **Getting the mod onto a client.** Apocalypssia is someone else's pack, so it will never ship
  `luna-modsync`: every player adds one jar to `mods/` by hand, once. The refusal message and the
  pack page walk through that for the CurseForge app (Open Folder) and Modrinth App, and that
  page is worth getting right, because it is the one manual step in the whole flow. It also means
  the baseline moves whenever the pack's author publishes a new version: the operator imports it
  as a new release when the server follows it, and never otherwise.

Each loader module is one jar for both sides (`side = BOTH`): the dedicated server loads the
gate and the authoring commands, the client loads the updater. It shades `luna-modsync-api` and
depends on nothing else luna ships, because a player's client has no LunaCore.

## Releases: target state, with patches as the record

Every release publishes two things:

- a **manifest**: the whole managed state of the pack at that version (every file it owns,
  its hash, size, where to download it, how to treat it);
- a **patch** from the previous release: the operations that turn version N-1 into N (add,
  replace, delete, option changes), with the release notes. This is what an agent authors,
  what the update screen lists, and what the console will show as history.

The client applies an update by **reconciling its game directory against the target
manifest**, not by replaying patches. Replaying needs the client to sit exactly at the patch's
base; reconciling gives the same result from any starting point, which covers four cases with
one code path: the next version, several versions behind, a player who edited or deleted a
managed file, and a fresh install that has only the loader and this mod. Only files whose hash
differs are downloaded, so the bytes moved are the patch's bytes either way.

### Manifest (`packs/<pack>/versions/<n>/manifest.json`, signed)

```json
{
	"format": 1,
	"pack": "townscape",
	"version": 7,
	"loader": "neoforge",
	"minecraft": "1.21.1",
	"loaderVersion": "21.1.265",
	"created": "2026-12-17T10:00:00Z",
	"files": [
		{ "path": "mods/create-1.21.1-6.0.4.jar", "sha512": "…", "size": 1234,
		  "policy": "replace", "urls": ["https://cdn.modrinth.com/data/…/create-1.21.1-6.0.4.jar"] },
		{ "path": "config/jei/jei-client.ini", "sha512": "…", "size": 88,
		  "policy": "seed", "urls": ["https://dl.mc.belikhun.dev/blobs/sha512/…"] }
	],
	"options": { "resourcePacks": "[\"vanilla\",\"file/townscape.zip\"]" },
	"retired": [
		{ "path": "mods/oldmod-1.0.jar", "sha512": ["…"] }
	]
}
```

- **`policy`**: `replace` keeps the file exactly as shipped (mods, enforced configs);
  `seed` writes it only when it is missing, so a player's own keybinds or a client-side config
  survive updates.
- **`options`**: keys enforced in `options.txt`, merged line by line, everything else the
  player set is kept. `options.txt` is never a managed file.
- **`retired`**: every path the pack once shipped and no longer does, cumulative across all
  versions, with every hash the pack ever shipped there. A file is deleted only when its
  content is one of those hashes, so a mod the player added at the same path is left alone.
- **`urls`**: a mod Modrinth hosts is referenced on Modrinth's CDN (found by hash when the
  release is built), so nothing is rehosted that does not need to be; everything else is a
  blob on `dl.mc.belikhun.dev`. The hash is checked whatever the source.
- Paths the pack does not list are never touched: a player's extra mods, shaders, saves.

### Channel (`packs/<pack>/channel.json`, signed)

The small document a client polls: pack id, display name, loader + game + loader version, the
latest version, the hosts the pack is played on, and the key id. One request answers "is there
an update".

### Patch (`packs/<pack>/patches/<n>.json`, signed)

`{ "from": 6, "to": 7, "notes": "…", "ops": [ { "op": "add|replace|delete|seed|option", … } ] }`,
derived from the two manifests when a release is built. Size of the download and the changelog
both come from it.

## Trust

Updates install code on players' machines, so every channel, manifest and patch is signed with
**Ed25519** (in the JDK since 15, nothing to ship) by a key that lives only on the server
(`<instance>/modsync/keys/`, mode 600). `dl.mc.belikhun.dev` only stores bytes: a compromised or
mistaken host cannot make a client install anything, because the client verifies the signature
and then every file's sha512.

The client pins the pack's public key on first contact (the server's handshake hands it over,
and the pack page shows its fingerprint). After that a different key is refused. Rotation, when
needed, is a manifest field signed by the old key naming the new one.

Paths are confined to the game directory: `..`, absolute paths, symlinked parents and Windows
device names are refused. Inside it a release may change any file (the user's call, 2026-12-17),
except modsync's own `.luna-modsync/` and `options.txt`, which only changes key by key through
the manifest's `options`. Importing a client install still skips players' data (saves, logs,
screenshots, the launcher's folders, map caches), so it does not end up in a pack by accident.

**The mod updates itself like any other file.** Every publish copies the server's own jar into
the client tree as `mods/luna-modsync-<loader>-<minecraft>.jar` and removes any other
`mods/luna-modsync*.jar` there. On the client, a release that ships the mod also deletes the
running jar when it sits under another name, and any other `luna-modsync*.jar` in `mods/`, since
the loader refuses a mod present twice. The page offers the jar under that same name, so a fresh
install already matches. The Patcher runs from a temporary copy of the jar, so replacing the jar
it came from is safe.

## The connection

**Server side (the gate).**
- NeoForge 1.21.1: a configuration task. Our payload channel is registered optional, so a
  client without the mod still reaches the configuration phase; the task asks
  `listener.hasChannel(…)` and disconnects it with the Vietnamese message and the pack's URL.
  Otherwise it sends `hello { pack, required version, channel URL, public key }` and waits for
  the client's `state { pack, version }`.
- Forge 1.20.1 (first), as built: the client registers the `lunamodsync:state` channel with the
  version string `ms1|<pack>|<version>` (`ms1|-` with no pack yet). FML puts every channel's
  version in the client's mod list reply, so the server learns the client's state without a
  packet of its own, and Ambassador has nothing extra to relay. Both sides accept any version, so
  FML never refuses on our account. Forge reads a channel's version once, when it is registered;
  the one update that needs no restart rewrites it by reflection before rejoining.
  The server holds each login open with `PlayerNegotiationEvent.enqueueWork`, reads the mod list
  (`NetworkHooks.getConnectionData`) on the next server ticks, and lets the player in or
  disconnects them. A client without Forge never sends a mod list and counts as "no mod" at once;
  a modded client whose list has not arrived after 20 s is let in, since vanilla drops a login at
  30 s anyway.
  The hello (pack, name, version, host, public key, page, hosts) travels in the disconnect message
  itself, as the `insertion` of an empty component: base64url JSON after `lunamodsync-hello:`.
  It is invisible, and survives velocity wrapping the reason. The client reads it off the
  disconnected screen, or, in warn mode, off the chat line.
- A client below the required version is disconnected with the update reason; by then its mod
  has already started the update (below).

**Client side.**
- There is no check before connecting: the handshake answers it, and a second request to dl on
  every join bought nothing. A player who is behind is disconnected with the hello; the mod
  replaces the disconnected screen with the update screen.
- `hello` with a higher version, or a pack the client has never seen, opens the update screen. Adopting a new pack (a fresh install with only the
  mod) asks first, showing the pack's name, size and key fingerprint; a later update of a pack
  already adopted runs on its own, with progress and a cancel button.
- A game directory belongs to one pack. A handshake naming a different pack is refused with a
  message saying which pack this install belongs to.

**Applying.** Nothing in the game directory changes while the game runs, because Windows locks
every loaded jar. The game process downloads and verifies everything into
`.luna-modsync/staging/<version>/`, writes a plain-text **journal** (`move`, `delete`,
`options`, `launch`), copies its own jar to a temporary directory and starts a helper from that
copy: `java -cp <copy> dev.belikhun.luna.modsync.api.apply.Patcher <journal>`. Then it quits. The
helper waits for the game's PID to exit, executes the journal step by step (renames on the same
volume, so it takes well under a second), marks each step done, and relaunches the game. The
helper has no dependencies, not even Gson, because it runs outside the game's classpath.

If the helper dies halfway (a launcher's job object can kill children on Windows), the mod finds
the unfinished journal on the next start, says so, and runs it again; every step is idempotent.

**Relaunching.** The command is rebuilt from the running process: the java binary
(`ProcessHandle.info().command()`), the JVM flags (`RuntimeMXBean`), and the program arguments
from `/proc/self/cmdline` on Linux or the process's command line through CIM on Windows (Java
cannot read another process's arguments on Windows, and `sun.java.command` loses quoting).
Launchers that feed the game its arguments on stdin (Prism, MultiMC: main class
`org.prismlauncher.EntryPoint`) cannot be relaunched from outside; there the screen tells the
player to start the game again, and everything else still happens.

**Reconnecting** is a file, not an argument: `.luna-modsync/reconnect.txt` (the hello's first host, expiring
after ten minutes; the server a player was joining is not known yet during login). On the next title screen the mod joins that server, whether the helper
relaunched the game or the player did.

## Authoring on the server

The pack's source is a directory in the server instance: `<instance>/modsync/client/`, laid out
like a client's game directory (`mods/`, `config/`, `resourcepacks/`, …), with
`modsync/pack.json` describing the pack (id, name, hosts, per-path policies by glob, enforced
options) and `modsync/server.json` the server's settings (dl URL, upload token, whether the gate
enforces). Commands, from the console (so `luna send`, MCP `instance_command`) or by an op:

```
modsync init <pack> <host> [name]   # config, signing key, empty client tree
modsync import <dir|zip>            # seed the client tree from an installed client pack
modsync reimport <dir|zip>          # replace the client tree with a newer client pack
modsync add modrinth <slug> [ver]   # fetch the right client build into mods/
modsync add url <url>               # any other public https file
modsync add file <path> <url>       # a file at a chosen path
modsync remove <path>
modsync status                      # what the next release would change, against the last one
modsync publish [notes…]            # build, sign, upload, make it the required version
modsync republish [notes…]          # publish even when nothing changed
modsync history                     # releases, with their notes and sizes
modsync revert <version>            # publish a new release equal to an old one
modsync gate <off|warn|enforce>
modsync reload                      # re-read modsync/ after editing it by hand
```

The upload token is `token` in `server.json` (mode 0600), or `MODSYNC_DL_TOKEN` in the server's
environment, which lets luna's secret store hold it.

Every command also writes its result to `modsync/report.json`, because an agent reads a file more
reliably than it scrapes a console line. `publish` reports progress as it goes (hashing,
Modrinth lookups, uploads) and is safe to run again after a failure: blobs already on the host
are skipped by hash.

## dl.mc.belikhun.dev (harbor service `luna-dl`)

A separate repo (`~/luna-dl`), deployed on harbor the way `luna-lyrics` is (preset bun, a `data`
volume, `harbor-push.sh`). It is a general file host for the network, not modsync-specific:

- **Blobs** are content-addressed (`/blobs/sha512/<hash>`), immutable, served with ranges so a
  dropped download resumes, and **closed**: reading one needs a download key (`DL_DOWNLOAD_KEYS`
  on the host; the mod jar carries one, built in from `MODSYNC_DOWNLOAD_KEY` or the
  `modsyncDownloadKey` Gradle property, never from git) or an upload token. Without one a blob
  answers 404, as if absent. This is how third-party jars that are not on Modrinth are hosted
  (the user's decision, 2026-12-17).
- **Files** are named paths in a **namespace** (`packs/townscape/…`, `mods/luna-modsync/…`,
  anything an instance wants to hand players), each pointing at a blob.
- **Writes** need a token scoped to a namespace prefix: `HEAD /blobs/sha512/<hash>` (with the token) to skip what is
  there, `PUT /api/blobs/sha512/<hash>` (the host checks the hash), `PUT /api/files/<ns>/<path>` to name
  it. Named files (channels, manifests, patches, the mod jar, the pages) are public.
- **Pages**: `/<pack>` is the page a refused player is sent to. It reads the pack's channel and
  offers the luna-modsync jar for that loader and game version, the loader's installer, three
  install steps in Vietnamese, and the key fingerprint. Short enough to type from a disconnect
  screen, since that screen cannot hold a clickable link.
- **Admin**: `DL_ADMIN_TOKEN` mints and revokes upload tokens (`scripts/token.ts`);
  `scripts/publish-mod.ts` uploads a build of the mod and updates `mods/luna-modsync/index.json`,
  which the pages read.

## Phases

0. **Spikes**, each a throwaway, answering one question:
   - the Forge 1.20.1 gate through velocity + Ambassador (above), on a disposable `--test` forge
     backend like `musictest`, never on apocalypssia;
   - relaunch from the CurseForge app on Windows: is the helper killed with the game, and does
     the rebuilt command line start the game;
   - how much of Apocalypssia 4.2.9 Modrinth knows by hash (decides how much luna-dl stores).
1. **`luna-modsync-api`**: formats, Ed25519 signing, the reconcile planner, path confinement,
   the journal and the `Patcher` helper, release building. Unit-tested without a game.
2. **`luna-dl`** on harbor: blob store, namespaces, tokens, the pack page.
3. **`luna-modsync-forge`**: gate, handshake, update screen, downloader, relaunch, reconnect;
   the authoring commands. Verified on the test backend with a real client.
4. **apocalypssia**: import 4.2.9 as release 1 (no client downloads anything), install the mod on
   the server with the gate in warn-only mode, let players add the mod, then enforce.
5. NeoForge for `create`/`townscape`; console and agent surface in luna (releases on the instance
   screen, the authoring commands through the existing console-command tools).

## Rollout on a live server

The gate has three modes in `server.json`: `off`, `warn` (a player without the mod, or behind,
joins and is told in chat where to get it) and `enforce`. apocalypssia starts on `warn`, so
turning the mod on never locks out the people playing that day.

## Open questions

- Mods whose licence forbids redistribution end up as blobs on `luna-dl`. Decided: upload them,
  behind the download key. The key is in every copy of the jar, so it keeps out passers-by, not a
  determined reader.
