package org.pinnaclesmp.fragguard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Main-thread maintenance admission protection. Paper's connection-validation
 * stages expose a profile, not a Player with authoritative Bukkit permissions.
 * Check the fully initialized player synchronously on join, before gameplay,
 * and repeat online checks for phase transitions and permission changes.
 */
final class MaintenanceAdmissionGate implements Listener, AutoCloseable {
    private static final LegacyComponentSerializer INPUT =
            LegacyComponentSerializer.legacyAmpersand();
    private final JavaPlugin plugin;
    private final MaintenanceCoordinator coordinator;
    private final LongSupplier clock;
    private final Component kickReason;
    private final Component loginDenial;
    // Only set during our synchronous admission kick, including its nested kick event.
    private Player denyingJoin;
    private volatile boolean activationPending;
    private volatile boolean cancellationPending;
    // An in-flight early countdown cancellation must remain tracked across
    // deadline expiry, even if CANCELLED is durably published before SQL unfreezes.
    private volatile long cancellationCountdownDeadlineMillis;
    private BukkitTask task;
    private boolean stopped;

    MaintenanceAdmissionGate(JavaPlugin plugin, MaintenanceCoordinator coordinator,
                             LongSupplier clock, String kickReason, String loginDenial) {
        this.plugin = Objects.requireNonNull(plugin);
        this.coordinator = Objects.requireNonNull(coordinator);
        this.clock = Objects.requireNonNull(clock);
        this.kickReason = INPUT.deserialize(Objects.requireNonNull(kickReason));
        this.loginDenial = INPUT.deserialize(Objects.requireNonNull(loginDenial));
    }

    void start() {
        if (stopped) throw new IllegalStateException("Cannot restart closed maintenance admission gate");
        if (task != null) return;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::enforceOnline, 0L, 20L);
        enforceOnline(); // Covers online players during an administrative plugin reload.
    }

    /**
     * Close the admission window *before* requesting a durable ACTIVE transition.
     * If the disk write fails, we deliberately retain the restriction until
     * an operator resolves/cancels the maintenance attempt.
     */
    boolean beginActivation(MaintenanceSnapshot countdown) {
        // A cancellation may still be saving while COUNTDOWN reaches zero.
        // Do not start a new freeze after cancellation has acquired its gate.
        if (stopped || cancellationPending
                || countdown.phase() != MaintenancePhase.COUNTDOWN) return false;
        MaintenanceSnapshot actual = coordinator.snapshot();
        if (actual.phase() != MaintenancePhase.COUNTDOWN
                || !actual.operationId().equals(countdown.operationId())
                || clock.getAsLong() < actual.countdownEndsAtMillis()) return false;
        activationPending = true;
        enforceOnline(); // Kick regular players now, not after the async metadata write.
        return true;
    }

    boolean cancellationInProgress() {
        return cancellationPending;
    }

    void activationCompleted() {
        activationPending = false;
        enforceOnline();
    }

    void activationFailed() {
        // A stale activation callback must not re-close admissions after
        // CANCELLED was saved and its SQLite unfreeze completed. An in-flight
        // cancellation independently holds admission until it is safe.
        if (coordinator.snapshot().phase() != MaintenancePhase.CANCELLED) {
            // A failed or uncertain activation otherwise remains fail-closed.
            activationPending = true;
        }
        enforceOnline();
    }

    void beginCancellation(boolean loggingPaused) {
        // Always track the asynchronous cancellation. An early countdown
        // cancellation must NOT kick anyone yet, but expiry during the save
        // must hold player admission until SQLite is writable again.
        MaintenanceSnapshot state = coordinator.snapshot();
        boolean wasRestricted = restricted() || loggingPaused;
        cancellationCountdownDeadlineMillis = state.phase() == MaintenancePhase.COUNTDOWN
                ? state.countdownEndsAtMillis() : 0L;
        cancellationPending = true;
        if (wasRestricted) activationPending = true;
        enforceOnline();
    }

    void cancellationCompleted() {
        // Called only after durable CANCELLED and the ordered SQLite unfreeze.
        cancellationPending = false;
        cancellationCountdownDeadlineMillis = 0L;
        activationPending = false;
        enforceOnline();
    }

    void cancellationFailed() {
        // Do not kick before an unexpired countdown, but keep the in-flight
        // cancellation tracked: an expired deadline or failed activation must
        // still fail closed until the operator can safely cancel again.
        if (restricted()) activationPending = true;
        enforceOnline();
    }

    boolean restricted() {
        MaintenanceSnapshot state = coordinator.snapshot();
        // Close admissions at the actual persisted deadline, even if the
        // countdown display's next once-per-second tick has not run yet.
        // The coordinator's job gate additionally fails closed on uncertain
        // maintenance metadata writes.
        return activationPending || coordinator.blocksNewJobs()
                || (state.phase() == MaintenancePhase.COUNTDOWN
                    && clock.getAsLong() >= state.countdownEndsAtMillis())
                || (cancellationPending && cancellationCountdownDeadlineMillis > 0L
                    && clock.getAsLong() >= cancellationCountdownDeadlineMillis);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        // Paper's join event runs on the server thread, after permissions can
        // be evaluated and before normal gameplay. Do not register the legacy
        // login event: merely listening to it disables Paper reconfiguration.
        // Leave earlier login/connection validation (bans, whitelist, etc.)
        // entirely to Paper and other plugins.
        Player player = event.getPlayer();
        if (stopped || !restricted() || !player.isConnected()
                || MaintenanceNoticeDisplay.bypass(player)) return;

        event.joinMessage(null);
        Player previous = denyingJoin;
        denyingJoin = player;
        try {
            // Preserve the configured admission denial, distinct from the
            // message for players already online when maintenance begins.
            player.kick(loginDenial);
        } finally {
            denyingJoin = previous;
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAdmissionKick(PlayerKickEvent event) {
        // Unlike a legacy login denial, a gameplay kick is cancellable.
        // Protect only our in-flight admission denial; do not change kicks
        // from other plugins or the ordinary periodic enforcement path.
        if (denyingJoin == event.getPlayer()
                && event.getCause() == PlayerKickEvent.Cause.PLUGIN
                && loginDenial.equals(event.reason())) {
            event.setCancelled(false);
            event.leaveMessage(null);
        }
    }

    /** Only call from the server thread: Bukkit players/permissions are not async-safe. */
    void enforceOnline() {
        if (stopped) return;
        MaintenancePhase phase = coordinator.snapshot().phase();
        if ((phase == MaintenancePhase.CANCELLED || phase == MaintenancePhase.IDLE)
                && !cancellationPending) {
            activationPending = false;
        }
        if (!restricted()) return;
        for (Player player : List.copyOf(Bukkit.getOnlinePlayers())) {
            if (!MaintenanceNoticeDisplay.bypass(player)) {
                player.kick(kickReason);
            }
        }
    }

    @Override
    public void close() {
        stopped = true;
        if (task != null) {
            task.cancel();
            task = null;
        }
    }
}
