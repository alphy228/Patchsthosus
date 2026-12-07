package patchsthosus;

import arc.Core;
import arc.Events;
import arc.util.CommandHandler;
import arc.util.Log;
import arc.util.Strings;
import mindustry.Vars;
import mindustry.game.EventType.BlockDestroyEvent;
import mindustry.game.EventType.CoreChangeEvent;
import mindustry.game.EventType.GameOverEvent;
import mindustry.game.EventType.PlayEvent;
import mindustry.game.EventType.ResetEvent;
import mindustry.game.EventType.RulesLoadEvent;
import mindustry.game.EventType.ServerLoadEvent;
import mindustry.game.EventType.Trigger;
import mindustry.game.EventType.UnitDestroyEvent;
import mindustry.game.EventType.WorldLoadBeginEvent;
import mindustry.game.EventType.WorldLoadEvent;
import mindustry.game.Team;
import mindustry.game.Teams.TeamData;
import mindustry.gen.Call;
import mindustry.gen.Groups;
import mindustry.gen.Player;

//вековой костыль
public final class XCORE {
    public static final String SETTING_ENABLED = "patchsthosus-xcorekastil";
    public static final String SETTING_GRACE_10S = "patchsthosus-xcorekastil-10s";
    public static final long START_GRACE_NANOS = 10_000_000_000L;

    private static boolean initialized = false;
    private static boolean originalCanGameOver = true;
    private static boolean capturedOriginal = false;
    private static boolean gameOverTriggered = false;
    private static boolean graceRestored = false;
    private static long playingNanos = 0L;
    private static long lastUpdateNanos = 0L;

    private XCORE() {}

    public static boolean isEnabled() {
        return Core.settings != null && Core.settings.getBool(SETTING_ENABLED, false);
    }

    public static boolean isGrace10s() {
        return Core.settings != null && Core.settings.getBool(SETTING_GRACE_10S, false);
    }

    public static void setOptions(boolean enabled, boolean grace10s) {
        Core.settings.put(SETTING_ENABLED, enabled);
        Core.settings.put(SETTING_GRACE_10S, grace10s);
        Core.settings.forceSave();
        applyImmediateRuleState();
    }

    public static void init() {
        if (initialized) return;
        initialized = true;

        Events.on(ResetEvent.class, e -> resetSession());
        Events.on(WorldLoadBeginEvent.class, e -> resetSession());

        Events.on(WorldLoadEvent.class, e -> {
            if (Vars.state == null || Vars.state.rules == null) return;
            originalCanGameOver = Vars.state.rules.canGameOver;
            capturedOriginal = true;
            restartSessionClock();
            if (shouldHoldCanGameOverFalse()) {
                Vars.state.rules.canGameOver = false;
            }
        });

        Events.on(RulesLoadEvent.class, e -> {
            if (e.rules == null) return;
            originalCanGameOver = e.rules.canGameOver;
            capturedOriginal = true;
            restartSessionClock();
            if (shouldHoldCanGameOverFalse()) {
                e.rules.canGameOver = false;
            }
        });

        Events.on(PlayEvent.class, e -> {
            if (Vars.state == null || Vars.state.rules == null) return;
            if (!shouldHoldCanGameOverFalse() || Vars.state.rules.canGameOver) {
                originalCanGameOver = Vars.state.rules.canGameOver;
                capturedOriginal = true;
            }
            restartSessionClock();
            if (shouldHoldCanGameOverFalse()) {
                Vars.state.rules.canGameOver = false;
            }
        });

        Events.on(GameOverEvent.class, e -> {
            gameOverTriggered = true;
            if (isEnabled() && Vars.state != null && Vars.state.rules != null && !Vars.state.rules.canGameOver) {
                Vars.state.rules.canGameOver = true;
                Call.setRules(Vars.state.rules);
            }
        });

        // Early clamps (run before plugins loaded alphabetically after patchsthosus).
        Events.run(Trigger.beforeGameUpdate, XCORE::suppressRuleIfNeeded);
        Events.run(Trigger.afterGameUpdate, XCORE::suppressRuleIfNeeded);
        Events.on(BlockDestroyEvent.class, e -> suppressRuleIfNeeded());
        Events.on(CoreChangeEvent.class, e -> suppressRuleIfNeeded());
        Events.on(UnitDestroyEvent.class, e -> suppressRuleIfNeeded());

        Events.run(Trigger.update, XCORE::onUpdate);

        // Register late listeners after all plugins have initialized so rules mutated in other
        // plugins' RulesLoadEvent / PlayEvent / afterGameUpdate handlers are clamped immediately.
        Events.on(ServerLoadEvent.class, s -> {
            Events.on(RulesLoadEvent.class, e -> {
                if (e.rules != null && shouldHoldCanGameOverFalse()) {
                    e.rules.canGameOver = false;
                }
            });
            Events.on(PlayEvent.class, e -> {
                if (Vars.state != null && Vars.state.rules != null && shouldHoldCanGameOverFalse()) {
                    Vars.state.rules.canGameOver = false;
                }
            });
            Events.on(WorldLoadEvent.class, e -> {
                if (Vars.state != null && Vars.state.rules != null && shouldHoldCanGameOverFalse()) {
                    Vars.state.rules.canGameOver = false;
                }
            });
            Events.run(Trigger.afterGameUpdate, XCORE::onAfterGameUpdate);
        });
    }

    public static void registerServerCommands(CommandHandler handler) {
        handler.register("xcorekastil", "[true/false] [10s:true/false]",
            "Persistently toggle vanilla gameover recreation that holds canGameOver=false until gameover, plus optional 10s start protection.",
            args -> {
                String reply = handleCommandArgs(args);
                if (reply.startsWith("Usage:")) {
                    Log.err("[Patchsthosus] @", reply);
                } else {
                    Log.info("[Patchsthosus] @", reply);
                }
            }
        );
    }

    public static void registerClientCommands(CommandHandler handler) {
        handler.<Player>register("xcorekastil", "[true/false] [10s:true/false]",
            "(Admin) Toggle xcorekastil vanilla gameover control and optional 10s start grace.",
            (args, player) -> {
                if (!player.admin) {
                    player.sendMessage("[scarlet]Admin permission required.");
                    return;
                }
                String reply = handleCommandArgs(args);
                if (reply.startsWith("Usage:")) {
                    player.sendMessage("[scarlet][Patchsthosus][] " + reply);
                } else {
                    player.sendMessage("[accent][Patchsthosus][] " + reply);
                }
            }
        );
    }

    private static String handleCommandArgs(String[] args) {
        if (args.length == 0) {
            return formatStatus("Status");
        }

        boolean nextEnabled = isEnabled();
        boolean nextGrace10s = isGrace10s();

        if (args.length == 1) {
            Boolean onlyGrace = parsePrefixedBool(args[0], "10s", "grace");
            if (onlyGrace != null) {
                nextGrace10s = onlyGrace;
            } else {
                Boolean parsedEnabled = parseBool(args[0]);
                if (parsedEnabled == null) {
                    return "Usage: xcorekastil [true|false] [10s:true|false]";
                }
                nextEnabled = parsedEnabled;
            }
        } else if (args.length == 2) {
            if ("10s".equalsIgnoreCase(args[0]) || "grace".equalsIgnoreCase(args[0])) {
                Boolean parsedGrace = parseBool(args[1]);
                if (parsedGrace == null) {
                    return "Usage: xcorekastil [true|false] [10s:true|false]";
                }
                nextGrace10s = parsedGrace;
            } else {
                Boolean parsedEnabled = parseBool(args[0]);
                Boolean parsedGrace = parsePrefixedBool(args[1], "10s", "grace");
                if (parsedGrace == null) {
                    parsedGrace = parseBool(args[1]);
                }
                if (parsedEnabled == null || parsedGrace == null) {
                    return "Usage: xcorekastil [true|false] [10s:true|false]";
                }
                nextEnabled = parsedEnabled;
                nextGrace10s = parsedGrace;
            }
        } else {
            return "Usage: xcorekastil [true|false] [10s:true|false]";
        }

        setOptions(nextEnabled, nextGrace10s);
        return formatStatus("Saved");
    }

    private static String formatStatus(String prefix) {
        String activeRule = (Vars.state != null && !Vars.state.isMenu() && Vars.state.rules != null)
            ? ", current map canGameOver=" + Vars.state.rules.canGameOver
            : "";
        return Strings.format("@: xcorekastil=@, 10s-start-grace=@.", prefix, isEnabled(), isGrace10s())
            .replace(".", activeRule + ".");
    }

    private static Boolean parsePrefixedBool(String raw, String... prefixes) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        for (String p : prefixes) {
            if (trimmed.regionMatches(true, 0, p + ":", 0, p.length() + 1)) {
                return parseBool(trimmed.substring(p.length() + 1));
            }
            if (trimmed.regionMatches(true, 0, p + "=", 0, p.length() + 1)) {
                return parseBool(trimmed.substring(p.length() + 1));
            }
        }
        return null;
    }

    private static Boolean parseBool(String raw) {
        if (raw == null) return null;
        return switch (raw.trim().toLowerCase()) {
            case "true", "on", "1", "yes" -> Boolean.TRUE;
            case "false", "off", "0", "no" -> Boolean.FALSE;
            default -> null;
        };
    }

    private static void resetSession() {
        originalCanGameOver = true;
        capturedOriginal = false;
        restartSessionClock();
    }

    private static void restartSessionClock() {
        gameOverTriggered = false;
        graceRestored = false;
        playingNanos = 0L;
        lastUpdateNanos = 0L;
    }

    private static boolean shouldHoldCanGameOverFalse() {
        if (gameOverTriggered) return false;
        if (Vars.state != null && Vars.state.gameOver) return false;
        if (isEnabled()) return true;
        return isGrace10s() && !graceRestored && playingNanos < START_GRACE_NANOS;
    }

    private static void applyImmediateRuleState() {
        if (Vars.state == null || Vars.state.isMenu() || Vars.state.rules == null || Vars.net.client()) return;
        if (Vars.state.gameOver || gameOverTriggered) return;

        if (shouldHoldCanGameOverFalse()) {
            if (Vars.state.rules.canGameOver) {
                Vars.state.rules.canGameOver = false;
                Call.setRules(Vars.state.rules);
            }
        } else {
            boolean target = capturedOriginal ? originalCanGameOver : true;
            if (Vars.state.rules.canGameOver != target) {
                Vars.state.rules.canGameOver = target;
                Call.setRules(Vars.state.rules);
            }
        }
    }

    private static void suppressRuleIfNeeded() {
        if (Vars.state == null || Vars.state.isMenu() || Vars.state.rules == null || Vars.net.client()) return;
        if (Vars.state.gameOver || gameOverTriggered) return;

        if (shouldHoldCanGameOverFalse() && Vars.state.rules.canGameOver) {
            Vars.state.rules.canGameOver = false;
            Call.setRules(Vars.state.rules);
        }
    }

    private static void onUpdate() {
        if (Vars.state == null || Vars.state.isMenu() || Vars.state.rules == null || Vars.net.client()) {
            lastUpdateNanos = 0L;
            return;
        }

        long now = System.nanoTime();
        if (Vars.state.isPlaying() && lastUpdateNanos != 0L) {
            long delta = now - lastUpdateNanos;
            if (delta > 0L) {
                playingNanos += delta;
            }
        }
        lastUpdateNanos = now;

        if (!isEnabled() && !isGrace10s()) return;
        if (Vars.state.gameOver || gameOverTriggered) return;

        // Grace-only mode (xcorekastil=false, 10s=true): hold canGameOver=false for 10s, then restore.
        if (!isEnabled()) {
            if (playingNanos < START_GRACE_NANOS) {
                suppressRuleIfNeeded();
            } else if (!graceRestored) {
                graceRestored = true;
                boolean target = capturedOriginal ? originalCanGameOver : true;
                if (Vars.state.rules.canGameOver != target) {
                    Vars.state.rules.canGameOver = target;
                    Call.setRules(Vars.state.rules);
                }
            }
            return;
        }

        suppressRuleIfNeeded();

        // When playing unpaused, onAfterGameUpdate() evaluates right after updateEntities()
        // (matching vanilla Logic.update()). When paused or waiting for players, afterGameUpdate
        // does not fire, so evaluate here just like vanilla Logic.update() lines 613-618.
        boolean afterGameUpdateWillRun = Vars.state.isGame() && !Vars.state.isPaused();
        if (!afterGameUpdateWillRun) {
            evaluateVanillaGameOver();
        }
    }

    private static void onAfterGameUpdate() {
        if (!isEnabled() && !isGrace10s()) return;
        if (Vars.state == null || Vars.state.isMenu() || Vars.state.rules == null || Vars.net.client()) return;
        if (Vars.state.gameOver || gameOverTriggered) return;

        suppressRuleIfNeeded();
        if (isEnabled()) {
            evaluateVanillaGameOver();
        }
    }

    private static void evaluateVanillaGameOver() {
        if (Vars.net.client() || Vars.world.isInvalidMap() || Vars.state.isEditor()) return;
        boolean inGameOrWaiting = Vars.state.isGame()
            || (Vars.netServer != null && Vars.netServer.isWaitingForPlayers());
        if (!inGameOrWaiting) return;
        if (Vars.state.gameOver || gameOverTriggered) return;

        if (isGrace10s() && playingNanos < START_GRACE_NANOS) {
            return;
        }

        if (Vars.state.isGame()) {
            Vars.state.enemies = Groups.unit.count(u -> u.team() == Vars.state.rules.waveTeam && u.isEnemy());
        }

        checkVanillaGameState();
    }

    /**
     * Direct recreation of vanilla {@code mindustry.core.Logic#checkGameState()} that keeps
     * {@code state.rules.canGameOver == false} until a gameover condition is actually met, then
     * flips {@code state.rules.canGameOver = true}, syncs rules, and fires {@link GameOverEvent}.
     */
    private static void checkVanillaGameState() {
        var state = Vars.state;
        var spawner = Vars.spawner;

        // campaign maps do not have a 'win' state!
        if (state.isCampaign()) {
            // gameover only when cores are dead
            if (state.teams.playerCores().size == 0 && !state.gameOver) {
                fireGameOverWithRule(state.rules.waveTeam, true);
            }

            // check if there are no enemy spawns
            if (state.rules.waves && spawner.countSpawns() + state.teams.cores(state.rules.waveTeam).size <= 0) {
                // if yes, waves get disabled
                state.rules.waves = false;
            }

            // if there's a "win" wave and no enemies are present, win automatically
            if (state.rules.waves && (state.enemies == 0 && state.rules.winWave > 0 && state.wave >= state.rules.winWave && !spawner.isSpawning()) ||
                (state.rules.attackMode && !state.rules.waveTeam.isAlive())) {

                if (state.rules.sector.preset != null && state.rules.sector.preset.attackAfterWaves && !state.rules.attackMode) {
                    // activate attack mode to destroy cores after waves are done.
                    state.rules.attackMode = true;
                    state.rules.waves = false;
                    Call.setRules(state.rules);
                } else {
                    Call.sectorCapture();
                }
            }
        } else {
            if (!state.rules.attackMode && state.teams.playerCores().size == 0 && !state.gameOver) {
                fireGameOverWithRule(state.rules.waveTeam, true);
            } else if (state.rules.attackMode) {
                // count # of teams alive
                int countAlive = state.teams.getActive().count(t -> t.isAlive() && t.team != Team.derelict);

                if ((countAlive <= 1 || (!state.rules.pvp && state.rules.defaultTeam.core() == null)) && !state.gameOver) {
                    // find team that won
                    TeamData left = state.teams.getActive().find(t -> t.isAlive() && t.team != Team.derelict);
                    fireGameOverWithRule(left == null ? Team.derelict : left.team, false);
                }
            } else if (!state.gameOver && state.rules.waves && (state.enemies == 0 && state.rules.winWave > 0 && state.wave >= state.rules.winWave && !spawner.isSpawning())) {
                fireGameOverWithRule(state.rules.defaultTeam, true);
            }
        }
    }

    private static void fireGameOverWithRule(Team winner, boolean setGameOverBeforeEvent) {
        gameOverTriggered = true;
        Vars.state.rules.canGameOver = true;
        Call.setRules(Vars.state.rules);
        if (setGameOverBeforeEvent) {
            Vars.state.gameOver = true;
            Events.fire(new GameOverEvent(winner));
        } else {
            Events.fire(new GameOverEvent(winner));
            Vars.state.gameOver = true;
        }
    }
}
