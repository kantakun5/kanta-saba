package dev.fugu.life.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.companion.LifeCompanionUiService.OpenUiResult;
import dev.fugu.life.companion.LifeCompanionUiService.OutboundFrame;
import dev.fugu.life.companion.SessionGens;
import dev.fugu.life.companion.UiStateUnavailableException;
import dev.fugu.life.core.LifeWireCodec;

/**
 * Wave 3 Lane 4b command executor for {@code /life}, {@code /life1} and
 * {@code /life2} (P1 async fix): argument parsing and session capture happen
 * on the main thread, but every DB-touching service call runs on the bounded
 * DB executor ({@link LifePluginRuntime}) and player-visible results return
 * through {@code runOnMain} with an online/generation re-check. Queue
 * saturation answers with the busy chat message instead of blocking or
 * throwing. No real skill effect, economy, tax, protection or
 * external-plugin linkage exists here: skill slots are refused as
 * {@code FEATURE_DISABLED} (Wave 2 not connected), and the only
 * argument-taking paths are verification-fixture-only (consent prompt for
 * {@code /life1|2 <targetPlayerName>} and FLV1 draw check for
 * {@code /life vfx}), both explicitly effect-free. The plugin reference may
 * be {@code null} only in unit tests.
 */
public final class LifeCommandExecutor implements CommandExecutor {

    private final JavaPlugin plugin;
    private final LifeCompanionUiService service;
    private final LifeCompanionBridge bridge;
    private final LifePluginRuntime runtime;

    public LifeCommandExecutor(JavaPlugin plugin, LifeCompanionUiService service,
                               LifeCompanionBridge bridge) {
        this(plugin, service, bridge, null);
    }

    public LifeCommandExecutor(JavaPlugin plugin, LifeCompanionUiService service,
                               LifeCompanionBridge bridge, LifePluginRuntime runtime) {
        this.plugin = plugin;
        this.service = Objects.requireNonNull(service, "service");
        if (bridge != null && bridge.service() == service) {
            this.bridge = bridge;
            this.runtime = runtime != null ? runtime : bridge.runtime();
        } else {
            this.runtime = runtime != null ? runtime
                    : (plugin == null ? new DirectLifePluginRuntime()
                            : new BukkitLifePluginRuntime(plugin));
            this.bridge = new LifeCompanionBridge(plugin, service, this.runtime);
        }
    }

    Logger logger() {
        return plugin != null ? plugin.getLogger()
                : Logger.getLogger(LifeCommandExecutor.class.getName());
    }

    LifePluginRuntime runtime() {
        return runtime;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            try {
                sender.sendMessage(LifeCommandLogic.PLAYER_ONLY_MESSAGE);
            } catch (RuntimeException ignored) {
                // Non-player senders must never crash command dispatch.
            }
            return true;
        }
        String name = command != null ? command.getName() : label;
        return onPlayerCommand(player, name, args);
    }

    /** Player-command dispatch (also the unit-test entry point). */
    boolean onPlayerCommand(Player player, String commandName, String[] args) {
        if (player == null) {
            return false;
        }
        String name = commandName == null ? "" : commandName.toLowerCase(Locale.ROOT);
        String[] safeArgs = args == null ? new String[0] : args;
        try {
            if ("life".equals(name)) {
                return handleLife(player, safeArgs);
            }
            int slot = LifeCommandLogic.slotForCommandName(name);
            if (slot > 0) {
                return handleSkill(player, slot, safeArgs);
            }
            return false;
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life command failed", ex);
            sendChat(player, "生活職コマンドの処理に失敗しました");
            return true;
        }
    }

    private boolean handleLife(Player player, String[] args) {
        LifeCommandLogic.LifeAction action =
                LifeCommandLogic.parseLifeArgs(args, service.verificationFixture());
        if (action == LifeCommandLogic.LifeAction.VFX_UNAVAILABLE) {
            sendChat(player, LifeCommandLogic.VFX_UNAVAILABLE_MESSAGE);
            return true;
        }
        UUID playerId = player.getUniqueId();
        UUID worldId = worldId(player);
        if (worldId == null) {
            sendChat(player, LifeCommandLogic.UI_UNAVAILABLE_MESSAGE);
            return true;
        }
        SessionGens gens = service.onPlayerSession(playerId, worldId);
        if (action == LifeCommandLogic.LifeAction.VFX_VERIFICATION) {
            handleVfx(player, playerId, gens);
            return true;
        }
        boolean accepted = submitDbTask(() -> {
            OpenUiResult result;
            try {
                result = service.openUi(playerId);
            } catch (RuntimeException ex) {
                logger().log(Level.FINE, "life openUi failed", ex);
                runtime.runOnMain(() -> {
                    if (bridge.canDeliverTo(player, playerId, gens)) {
                        sendChat(player, LifeCommandLogic.UI_UNAVAILABLE_MESSAGE);
                    }
                });
                return;
            }
            if (!result.success()) {
                runtime.runOnMain(() -> {
                    if (bridge.canDeliverTo(player, playerId, gens)) {
                        sendChat(player, LifeCommandLogic.UI_UNAVAILABLE_MESSAGE);
                    }
                });
                return;
            }
            List<OutboundFrame> frames = new ArrayList<>(result.frames());
            try {
                frames.add(new OutboundFrame(playerId, service.encodeHudSnapshot(playerId)));
            } catch (UiStateUnavailableException unavailable) {
                logger().log(Level.FINE, "life HUD snapshot unavailable after openUi");
            }
            runtime.runOnMain(() -> bridge.deliverOutbound(frames));
        });
        if (!accepted) {
            sendChat(player, LifeCommandLogic.BUSY_MESSAGE);
        }
        return true;
    }

    private void handleVfx(Player player, UUID playerId, SessionGens gens) {
        int x = 0;
        int y = 64;
        int z = 0;
        if (player.getLocation() != null) {
            x = player.getLocation().getBlockX();
            y = player.getLocation().getBlockY();
            z = player.getLocation().getBlockZ();
        }
        final int fx = x;
        final int fy = y;
        final int fz = z;
        boolean accepted = submitDbTask(() -> {
            List<byte[]> frames = new ArrayList<>();
            frames.addAll(service.encodeVfxSonar(playerId,
                    LifeCommandLogic.verificationSonarPoints(fx, fy, fz),
                    LifeCommandLogic.SONAR_TTL_MS));
            frames.addAll(service.encodeWandGhost(playerId,
                    LifeCommandLogic.verificationWandCells(fx, fy, fz),
                    LifeCommandLogic.WAND_TTL_MS));
            runtime.runOnMain(() -> {
                if (bridge.canDeliverTo(player, playerId, gens)) {
                    bridge.sendFrames(player, frames);
                    sendChat(player, "FLV1 描画検証（ソナー/ワンドゴースト・実効果 OFF）を送信しました");
                }
            });
        });
        if (!accepted) {
            sendChat(player, LifeCommandLogic.BUSY_MESSAGE);
        }
    }

    private boolean handleSkill(Player player, int slot, String[] args) {
        UUID playerId = player.getUniqueId();
        UUID worldId = worldId(player);
        if (worldId == null) {
            sendChat(player, LifeCommandLogic.skillPreparingMessage(slot));
            return true;
        }
        SessionGens gens = service.onPlayerSession(playerId, worldId);
        LifeCommandLogic.SkillCommand parsed =
                LifeCommandLogic.parseSkillCommand(slot, args, service.verificationFixture());
        if (parsed.consentVerification()) {
            handleConsentVerification(player, playerId, gens, slot, parsed.targetPlayerName());
            return true;
        }
        sendChat(player, LifeCommandLogic.skillPreparingMessage(slot));
        boolean accepted = submitDbTask(() -> {
            long latest = 0L;
            try {
                latest = service.latestStateVersion(playerId);
            } catch (RuntimeException ex) {
                logger().log(Level.FINE, "life state version read skipped", ex);
            }
            byte[] frame = LifeWireCodec.encode(new LifeWireCodec.ActionResult(
                    gens.sessionGen(), gens.worldTransitionGen(), "cmd-life" + slot,
                    LifeCompanionUiService.OUTCOME_REJECTED,
                    LifeCompanionUiService.REASON_FEATURE_DISABLED,
                    latest, false, null));
            List<OutboundFrame> frames = List.of(new OutboundFrame(playerId, frame));
            runtime.runOnMain(() -> bridge.deliverOutbound(frames));
        });
        if (!accepted) {
            sendChat(player, LifeCommandLogic.BUSY_MESSAGE);
        }
        return true;
    }

    private void handleConsentVerification(Player caster, UUID casterId, SessionGens casterGens,
                                           int slot, String targetName) {
        Player target = resolveOnlinePlayer(caster, targetName);
        if (target == null) {
            sendChat(caster, "対象プレイヤーがオンラインではありません: " + targetName);
            return;
        }
        UUID targetId = target.getUniqueId();
        if (targetId.equals(casterId)) {
            sendChat(caster, "自分自身には同意検証を発行できません");
            return;
        }
        String targetDisplayName = target.getName();
        UUID targetWorld = worldId(target);
        SessionGens targetGens = null;
        if (targetWorld != null) {
            targetGens = service.onPlayerSession(targetId, targetWorld);
        }
        final SessionGens capturedTargetGens = targetGens;
        boolean accepted = submitDbTask(() -> {
            LifeCompanionUiService.ConsentIssueVerification issued;
            try {
                issued = service.issueConsentForVerification(casterId, targetId,
                        LifeCommandLogic.VERIFICATION_JOB_ID, slot);
            } catch (RuntimeException ex) {
                logger().log(Level.FINE, "life consent verification issue failed", ex);
                runtime.runOnMain(() -> {
                    if (bridge.canDeliverTo(caster, casterId, casterGens)) {
                        sendChat(caster, "同意検証プロンプトを発行できませんでした");
                    }
                });
                return;
            }
            final LifeCompanionUiService.ConsentIssueVerification issuedFrame = issued;
            runtime.runOnMain(() -> {
                bridge.deliverOutbound(issuedFrame.frames());
                if (bridge.canDeliverTo(caster, casterId, casterGens)) {
                    sendChat(caster, "同意検証プロンプトを " + targetDisplayName + " へ発行しました（consentId="
                            + issuedFrame.consentId() + "・実効果 OFF）");
                }
                // Recipient generations are re-validated per-frame inside
                // deliverOutbound (frame generations vs current sessions);
                // capturedTargetGens documents the target session at submit.
                if (capturedTargetGens == null) {
                    logger().log(Level.FINE, "consent target had no captured session at submit");
                }
            });
        });
        if (!accepted) {
            sendChat(caster, LifeCommandLogic.BUSY_MESSAGE);
        }
    }

    private boolean submitDbTask(Runnable task) {
        try {
            return runtime.submitDbTask(task);
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life db submit failed", ex);
            return false;
        }
    }

    private Player resolveOnlinePlayer(Player executor, String targetName) {
        try {
            Server server = executor.getServer();
            if (server != null) {
                Player target = server.getPlayerExact(targetName);
                if (target != null) {
                    return target;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through to the static lookup guard below.
        }
        try {
            return Bukkit.getServer() != null ? Bukkit.getPlayerExact(targetName) : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private UUID worldId(Player player) {
        try {
            return player.getWorld() == null ? null : player.getWorld().getUID();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void sendChat(Player player, String message) {
        try {
            player.sendMessage(message);
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "life chat send skipped", ex);
        }
    }
}
