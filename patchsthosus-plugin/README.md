# Patchsthosus server plugin

## Hidden wall building optimization

During loading of converted Asthosus maps, after Mindustry computes static wall darkness, the plugin replaces fully black interior converted `dp-*` MemoryBlock wall fallbacks with vanilla `stone-wall`. It checks the tile and its 3×3 neighbours for full static darkness to avoid replacing visible or partially visible edges. Fog, lighting, and map-border darkness are not used as a reason to replace a wall. Functional walls and ordinary memory blocks are not targeted. The original map file is not changed during hosting; **exporting a converted map does save the stone replacements**. Changing surrounding walls later may expose the stone, since replacement is permanent for the loaded world. Converted solid, tile-filling static-tree fallbacks with the same signature are also eligible.

## Gameover protection (`xcorekastil`) and resource visibility

For servers running administration plugins whose custom gameover overrides misbehave whenever `canGameOver` is `true`, `XCORE` provides an optional persistent toggle (`xcorekastil [true/false] [10s:true/false]`, both `false` by default):

- **`xcorekastil true`**: Holds `state.rules.canGameOver` at `false` throughout the match and evaluates vanilla Mindustry `Logic.checkGameState()` conditions directly. Only when vanilla gameover conditions are satisfied does it flip `canGameOver` to `true`, synchronize rules to clients, and fire `GameOverEvent`.
- **10-second startup protection** (`xcorekastil true true` or `xcorekastil 10s true`): Prevents matches from ending during the first 10 seconds of active play after starting.

For converted Asthosus maps, the plugin derives resource visibility from the loaded DataPatch assets rather than resource name prefixes. Items and liquids defined by the loaded assets, and existing resources referenced in content or patches (including vanilla sand), are retained. Other resources get a temporary `hidden: true` patch sent to clients with the world and removed when the world is unloaded; it is not saved into exported maps. All content assets loaded for the map are treated as belonging to the mod, so mixing unrelated content packs will also retain their resources. If any content or patch cannot be inspected, the plugin skips resource hiding and logs a warning. Resources are not deleted, and `hidden` only affects UI elements that honor that flag: for example, existing items can still appear in core inventory. Other maps are unaffected by the visibility patch.

Build using Java 17:

```sh
cd patchsthosus-plugin
./gradlew jar
```

Install `build/libs/patchsthosus-plugin.jar` in the server's `config/mods/`, with the matching DataPatch assets already installed as before. The server log reports the number of replaced walls. No client mod is needed. Test with a copy of a map before production use.

To run the isolated integration smoke test (requires JDK 17+, Python 3 and the matching server release jar):

```sh
python3 tests/integration.py /path/to/server-release.jar
```

The test checks resource references, vanilla override patches, unrelated resources (including a `dp-*` resource), rollback, fail-open behavior, `xcorekastil` persistence, `canGameOver` clamping, vanilla gameover recreation, and the optional 10-second start grace period. It does not replace testing a real Asthosus map with a client.
