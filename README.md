# Paper Heightmap Remover

Offline CLI for removing cached chunk heightmaps from standard Minecraft Anvil
region files. Paper regenerates the cache when each chunk is loaded again.
NBT parsing and serialization use the maintained `ens-gijs/NBT` fork rather
than a project-local format implementation. The fork is published to Maven
Central and supports Minecraft 26.1+ data versions.

## Safety first

Stop Paper completely before running the tool. Apply mode is the default:

```text
java -jar paper-heightmap-remover-0.1.0-all.jar [server-directory]
java -jar paper-heightmap-remover-0.1.0-all.jar --dry-run [server-directory]
java -jar paper-heightmap-remover-0.1.0-all.jar --backup [server-directory]
```

The tool honors `bukkit.yml` `settings.world-container` and
`server.properties` `level-name`. An explicit world path can be supplied with
`--world <path>`. It discovers legacy dimensions and 26.1+ custom dimensions.
It refuses to process a world whose `session.lock` is held by another process.

### Pterodactyl

Pterodactyl installations are detected automatically through `P_SERVER_UUID`.
After processing, the CLI stays alive until Pterodactyl sends `stop`, `exit`,
`quit`, or SIGTERM. This prevents Pterodactyl crash detection from restarting
the server container after a successful offline run. The behavior can also be
enabled explicitly with `--wait-for-stop`.

Console warnings are also appended to `<world>/.heightmap-remover.log`, so
unsafe chunk locations and region-level skips remain available after the CLI
exits or Pterodactyl restarts the container.

Each chunk is validated independently. Invalid or truncated chunks are warned
about and preserved byte-for-byte. Processing failures fall back to the
original chunk payload. Changed regions are written to a temporary file,
verified, and atomically replaced. Pass `--backup` to save originals in a
timestamped `.heightmap-remover-backups` directory with a manifest. Unsafe chunk
slots are cleared in the location table so Minecraft can regenerate those chunks.

## Build

Requires JDK 21. The repository includes the Gradle Wrapper, so Gradle does not
need to be installed separately:

```bash
./gradlew fatJar
```

The first release intentionally supports Anvil `.mca` files only. `LINEAR_V2`,
`B_LINEAR`, a Paper plugin adapter, and broader region optimizations are future
roadmap items.

References: [Anvil format](https://minecraft.wiki/w/Anvil_file_format),
[26.1 world layout](https://mcreference.com/guides/minecraft-26-1-world-folder-layout),
and [Paper server properties](https://docs.papermc.io/paper/reference/server-properties/).

## Future roadmap

- Paper plugin adapter using the same processing core, with server-aware
  scheduling and loaded-chunk coordination.
- `LINEAR_V2` and `B_LINEAR` storage support after their format-specific
  validation and recovery behavior is designed.
- Optional, separately enabled region repacking or recompression. These are not
  part of heightmap removal and will never be implicit.

`WorldRegionOptimizer` is useful related prior art for broader region
optimization, but this project intentionally starts with the narrower,
offline-safe heightmap operation.
