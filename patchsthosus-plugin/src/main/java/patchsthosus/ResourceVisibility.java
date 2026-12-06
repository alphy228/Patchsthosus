package patchsthosus;

import arc.struct.ObjectSet;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.serialization.JsonReader;
import arc.util.serialization.JsonValue;
import arc.util.serialization.JsonWriter;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.mod.data.ContentAsset;
import mindustry.mod.data.DataAsset;
import mindustry.mod.data.PatchAsset;
import mindustry.type.Item;
import mindustry.type.Liquid;

/** Derives the resources to keep from the content and patches actually loaded for this map. */
final class ResourceVisibility {
    static final String PATCH_PATH = "zzzz-patchsthosus-hidden-resources.json";

    private ResourceVisibility() {}

    /**
     * Content must already be loaded: ContentAsset.content then identifies the actual registered
     * resource, without relying on a name prefix. Asset references are checked against the live
     * content registry, including vanilla resources used in recipes and vanilla override patches.
     * If any asset cannot be inspected, fail open instead of hiding potentially needed resources.
     */
    static PatchAsset createPatch(Seq<DataAsset> sourceAssets) {
        ObjectSet<String> usedItems = new ObjectSet<>();
        ObjectSet<String> usedLiquids = new ObjectSet<>();
        int contentCount = 0;
        try {
            for (DataAsset asset : sourceAssets) {
                if (asset instanceof ContentAsset content) {
                    contentCount++;
                    if (content.errored || content.content == null) {
                        throw new IllegalStateException("content failed to load: " + content.path);
                    }
                    if (content.content instanceof Item item) usedItems.add(item.name);
                    if (content.content instanceof Liquid liquid) usedLiquids.add(liquid.name);
                    scanJson(content.data, usedItems, usedLiquids);
                } else if (asset instanceof PatchAsset patch && !PATCH_PATH.equals(patch.path)) {
                    if (patch.error) throw new IllegalStateException("patch failed to load: " + patch.path);
                    scanJson(patch.patch, usedItems, usedLiquids);
                }
            }
            if (contentCount == 0) throw new IllegalStateException("no mod content assets");
        } catch (Exception ex) {
            Log.warn("[Patchsthosus] Resource visibility not changed: could not inspect mod assets (@).", ex.getMessage());
            return null;
        }

        JsonValue root = new JsonValue(JsonValue.ValueType.object);
        root.addChild("name", new JsonValue("patchsthosus-hidden-resources"));
        int hiddenItems = 0, hiddenLiquids = 0;
        for (Item item : Vars.content.items()) {
            if (item != null && item.name != null && !usedItems.contains(item.name)) {
                root.addChild("item." + item.name + ".hidden", new JsonValue(true));
                hiddenItems++;
            }
        }
        for (Liquid liquid : Vars.content.liquids()) {
            if (liquid != null && liquid.name != null && !usedLiquids.contains(liquid.name)) {
                root.addChild("liquid." + liquid.name + ".hidden", new JsonValue(true));
                hiddenLiquids++;
            }
        }
        PatchAsset patch = new PatchAsset(root.toJson(JsonWriter.OutputType.json));
        patch.setPath(PATCH_PATH);
        Log.info("[Patchsthosus] Resource visibility from mod assets: @ items and @ liquids retained; @ items and @ liquids hidden.",
            usedItems.size, usedLiquids.size, hiddenItems, hiddenLiquids);
        return patch;
    }

    private static void scanJson(String data, ObjectSet<String> items, ObjectSet<String> liquids) {
        // Jval accepts HJSON/JSON5 as well as the JSON emitted by the converter.
        JsonValue root = new JsonReader().parse(Jval.read(data).toString(Jval.Jformat.plain));
        scanValue(root, items, liquids);
    }

    private static void scanValue(JsonValue value, ObjectSet<String> items, ObjectSet<String> liquids) {
        if (value.name != null) {
            // For patches such as {"item.sand": {...}} or {"liquid.water.hidden": ...}.
            String[] path = value.name.split("\\.");
            if (path.length >= 2 && ("item".equals(path[0]) || "liquid".equals(path[0]))) {
                addReference(path[1], items, liquids);
            }
            // Resources can also be object keys in maps of resource -> amount.
            addReference(value.name, items, liquids);
            if ("description".equals(value.name) || "details".equals(value.name) || "name".equals(value.name)) return;
        }
        if (value.isString()) addReference(value.asString(), items, liquids);
        for (JsonValue child = value.child; child != null; child = child.next) scanValue(child, items, liquids);
    }

    private static void addReference(String raw, ObjectSet<String> items, ObjectSet<String> liquids) {
        if (raw == null) return;
        String name = raw.trim();
        if (name.startsWith("@")) name = name.substring(1);
        int slash = name.indexOf('/');
        if (slash >= 0) name = name.substring(0, slash).trim();
        // Exact registry lookup avoids treating ordinary words in descriptions as references.
        Item item = Vars.content.item(name);
        if (item != null) items.add(item.name);
        Liquid liquid = Vars.content.liquid(name);
        if (liquid != null) liquids.add(liquid.name);
    }
}
