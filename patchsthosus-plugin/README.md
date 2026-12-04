# Patchsthosus server plugin

## Hidden wall building optimization

During loading of converted Asthosus maps, after Mindustry computes static wall darkness, the plugin replaces fully black interior converted `dp-*` MemoryBlock wall fallbacks with vanilla `stone-wall`. It checks the tile and its 3×3 neighbours for full static darkness to avoid replacing visible or partially visible edges. Fog, lighting, and map-border darkness are not used as a reason to replace a wall. Functional walls and ordinary memory blocks are not targeted. The original map file is not changed during hosting; **exporting a converted map does save the stone replacements**. Changing surrounding walls later may expose the stone, since replacement is permanent for the loaded world. Converted solid, tile-filling static-tree fallbacks with the same signature are also eligible.

Build using Java 17:

```sh
cd patchsthosus-plugin
./gradlew jar
```

Install `build/libs/patchsthosus-plugin.jar` in the server's `config/mods/`, with the matching DataPatch assets already installed as before. The server log reports the number of replaced walls. No client mod is needed. Test with a copy of a map before production use.
