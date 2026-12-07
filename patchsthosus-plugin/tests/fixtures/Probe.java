package patchsthosus;

import arc.Events;
import arc.struct.Seq;
import arc.util.CommandHandler;
import mindustry.Vars;
import mindustry.content.Items;
import mindustry.content.Liquids;
import mindustry.ctype.ContentType;
import mindustry.game.EventType.GameOverEvent;
import mindustry.gen.Building;
import mindustry.mod.Plugin;
import mindustry.mod.data.ContentAsset;
import mindustry.mod.data.DataAsset;
import mindustry.mod.data.PatchAsset;
import mindustry.type.Item;

public class Probe extends Plugin {
  private int gameOverCount = 0;
  private boolean lastCanGameOverOnEvent = false;
  private String lastWinner = "none";

  @Override
  public void init() {
    Events.on(GameOverEvent.class, e -> {
      gameOverCount++;
      lastCanGameOverOnEvent = Vars.state.rules.canGameOver;
      lastWinner = e.winner == null ? "null" : e.winner.name;
      System.out.println("PROBE event=GameOver count=" + gameOverCount
          + " canGameOver=" + lastCanGameOverOnEvent + " winner=" + lastWinner);
    });
  }

  @Override
  public void registerServerCommands(CommandHandler handler) {
    handler.register("probe-rules", "Print test rules", args ->
        System.out.println("PROBE gameover=" + Vars.state.rules.canGameOver
            + " stateGameOver=" + Vars.state.gameOver
            + " cores=" + Vars.state.teams.playerCores().size
            + " events=" + gameOverCount));

    handler.register("probe-rogue-enable", "Simulate rogue plugin/processor setting canGameOver=true", args -> {
      Vars.state.rules.canGameOver = true;
      System.out.println("PROBE rogue-mutated=true");
    });

    handler.register("probe-kill-cores", "Destroy all player cores", args -> {
      Seq<Building> cores = new Seq<>();
      Vars.state.teams.playerCores().each(cores::add);
      for (Building core : cores) {
        core.kill();
      }
      System.out.println("PROBE killed-cores=" + cores.size + " remaining=" + Vars.state.teams.playerCores().size);
    });

    handler.register("probe-patch", "Test patch visibility", args -> {
      try {
        Item unrelatedDp = new Item("dp-unrelated-probe");
        ContentAsset item = new ContentAsset("probe-custom.json", ContentType.item, "{color: ffffff}");
        ContentAsset liquid = new ContentAsset("probe-liquid.json", ContentType.liquid, "{color: ffffff}");
        ContentAsset block = new ContentAsset("probe-crafter.json", ContentType.block,
            "{\"type\":\"GenericCrafter\",\"consumes\":{\"items\":[\"sand/2\"],\"liquid\":\"water/0.1\"},\"outputItem\":\"probe-custom/1\"}");
        PatchAsset override = new PatchAsset("{\"item.graphite\":{\"cost\":1.1}}");
        override.setPath("vanilla-override.json");
        Seq<DataAsset> assets = Seq.with(item, liquid, block, override);
        assets.sort();
        Vars.state.data.load(assets);
        Class<?> clazz = Class.forName("patchsthosus.ResourceVisibility", true, Class.forName("patchsthosus.AsthosusMapConverter").getClassLoader());
        var method = clazz.getDeclaredMethod("createPatch", Seq.class);
        method.setAccessible(true);
        PatchAsset patch = (PatchAsset) method.invoke(null, assets);
        if (patch == null) throw new RuntimeException("patch was not created");
        Seq<PatchAsset> patches = Vars.state.data.getPatches().copy();
        patches.add(patch);
        patches.sort();
        Vars.state.data.reloadPatches(patches);
        if (patch.error || !patch.warnings.isEmpty()) throw new RuntimeException("patch failed: " + patch.warnings);
        if (Items.sand.hidden || Liquids.water.hidden || Items.graphite.hidden) throw new RuntimeException("referenced vanilla resource hidden");
        if (Vars.content.item("dp-probe-custom").hidden || Vars.content.liquid("dp-probe-liquid").hidden) throw new RuntimeException("mod resource hidden");
        if (!Items.copper.hidden || !Liquids.slag.hidden || !unrelatedDp.hidden) throw new RuntimeException("unrelated resource not hidden");
        if (!Vars.state.data.getAllAssets().contains(patch)) throw new RuntimeException("patch missing from network asset list");
        String old = block.data;
        block.data = "{ broken:";
        if (method.invoke(null, assets) != null) throw new RuntimeException("invalid data did not fail open");
        block.data = old;
        Vars.state.data.unload();
        if (Items.copper.hidden || Liquids.slag.hidden || unrelatedDp.hidden) throw new RuntimeException("flags were not restored");
        System.out.println("PROBE patch=PASS");
      } catch (Throwable t) {
        System.out.println("PROBE patch=FAIL " + t);
        t.printStackTrace();
      }
    });
  }
}
