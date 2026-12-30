package org.pinnaclesmp.fragguard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MaintenanceAdmissionGateTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final UUID ADMIN = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final String KICK = "&cMaintenance is active. Please come back later.";
    private static final String DENY = "&cServer maintenance is underway.";
    private static final Component KICK_COMPONENT = LegacyComponentSerializer.legacyAmpersand().deserialize(KICK);
    private static final Component DENY_COMPONENT = LegacyComponentSerializer.legacyAmpersand().deserialize(DENY);

    @Test
    void registersOnlySupportedSynchronousJoinAndAdmissionKickHandlers() {
        var handlers = Arrays.stream(MaintenanceAdmissionGate.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(EventHandler.class))
                .collect(Collectors.toList());
        assertEquals(Set.of(PlayerJoinEvent.class, PlayerKickEvent.class),
                handlers.stream().map(method -> method.getParameterTypes()[0]).collect(Collectors.toSet()));
        assertEquals(2, handlers.size(), "No legacy/async login listener may be registered");
        for (var handler : handlers) {
            assertEquals(EventPriority.HIGHEST, handler.getAnnotation(EventHandler.class).priority());
        }
    }

    @Test
    void idleJoinAndReconnectLeavePermissionsAndMessagesUntouched() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        when(coordinator.snapshot()).thenReturn(MaintenanceSnapshot.idle());
        when(coordinator.blocksNewJobs()).thenReturn(false);
        Player ordinary = player(false, false);
        try (var gate = gate(coordinator)) {
            assertAllowed(gate, ordinary);
            assertAllowed(gate, ordinary);
            verify(ordinary, never()).isOp();
            verify(ordinary, never()).hasPermission(anyString());
        }
    }

    @Test
    void alreadyDisconnectedJoinDoesNotReplaceAnotherPluginsDenial() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        when(coordinator.snapshot()).thenReturn(MaintenanceSnapshot.idle());
        when(coordinator.blocksNewJobs()).thenReturn(true);
        Player disconnected = player(false, false);
        when(disconnected.isConnected()).thenReturn(false);
        try (var gate = gate(coordinator)) {
            assertAllowed(gate, disconnected);
            verify(disconnected, never()).isOp();
            verify(disconnected, never()).hasPermission(anyString());
        }
    }

    @Test
    void admissionKickIsProtectedWithoutChangingOtherPluginsKicks() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        when(coordinator.snapshot()).thenReturn(MaintenanceSnapshot.idle());
        when(coordinator.blocksNewJobs()).thenReturn(true);
        Player ordinary = player(false, false);
        Player other = player(false, false);
        try (var gate = gate(coordinator)) {
            var unrelated = cancelledKick(ordinary, Component.text("Other plugin"));
            var otherPlayer = cancelledKick(other, DENY_COMPONENT);
            var admission = cancelledKick(ordinary, DENY_COMPONENT);
            doAnswer(call -> {
                gate.onAdmissionKick(unrelated);
                gate.onAdmissionKick(otherPlayer);
                gate.onAdmissionKick(admission);
                return null;
            }).when(ordinary).kick(DENY_COMPONENT);
            assertDenied(gate, ordinary);
            assertTrue(unrelated.isCancelled());
            assertTrue(otherPlayer.isCancelled());
            assertFalse(admission.isCancelled(), "Do not let a cancelled kick bypass admission");
            assertNull(admission.leaveMessage());
            var later = cancelledKick(ordinary, DENY_COMPONENT);
            gate.onAdmissionKick(later);
            assertTrue(later.isCancelled(), "Admission-kick scope must be cleared");
        }
    }

    @Test
    void allowsEveryoneDuringCountdownAndDeniesOnlyUntrustedAfterActivation() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        when(coordinator.snapshot()).thenReturn(countdown);
        when(coordinator.blocksNewJobs()).thenAnswer(ignored ->
                coordinator.snapshot().blocksNewJobs());
        Player ordinary = player(false, false);
        Player operator = player(true, false);
        Player delegated = player(false, true);
        Player adminOnly = player(false, false);
        when(adminOnly.hasPermission("fragguard.admin")).thenReturn(true);
        AtomicLong clock = new AtomicLong(NOW + 1);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator, clock::get)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            assertAllowed(gate, ordinary);
            assertFalse(gate.beginActivation(countdown), "cannot activate before persisted deadline");
            clock.set(countdown.countdownEndsAtMillis());
            assertTrue(gate.beginActivation(countdown));
            assertFalse(gate.beginActivation(MaintenanceSnapshot.idle()));
            assertDenied(gate, ordinary);
            assertDenied(gate, adminOnly); // Admin commands do not implicitly bypass.
            assertAllowed(gate, operator);
            assertAllowed(gate, delegated);
            when(coordinator.snapshot()).thenReturn(countdown.withPhase(
                    MaintenancePhase.ACTIVE, "active"));
            gate.activationCompleted();
            assertDenied(gate, ordinary);
            assertAllowed(gate, operator);
        }
    }

    @Test
    void expiredCountdownDeniesLoginAndJoinBeforeDisplayDeadlineCallback() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        AtomicReference<MaintenanceSnapshot> state = new AtomicReference<>(countdown);
        AtomicLong clock = new AtomicLong(NOW + 599_999L);
        when(coordinator.snapshot()).thenAnswer(ignored -> state.get());
        when(coordinator.blocksNewJobs()).thenAnswer(ignored -> state.get().blocksNewJobs());

        Player regular = player(false, false);
        Player staff = player(false, true);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator, clock::get)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            assertAllowed(gate, regular);
            assertFalse(gate.restricted());
            clock.incrementAndGet(); // deadline reached; no display tick yet
            assertTrue(gate.restricted());
            assertDenied(gate, regular);
            assertAllowed(gate, staff);

            verify(regular).kick(DENY_COMPONENT);
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(regular, staff));
            assertTrue(gate.beginActivation(countdown));
            // The deadline callback immediately removes non-bypass players,
            // without waiting for the asynchronous ACTIVE state write.
            verify(regular).kick(KICK_COMPONENT);
            verify(staff, never()).kick(any(Component.class));
            state.set(countdown.withPhase(MaintenancePhase.ACTIVE, "active"));
            gate.activationCompleted();
            assertDenied(gate, regular);

            state.set(state.get().withPhase(MaintenancePhase.CANCELLED, "cancelled"));
            gate.enforceOnline(); // cancellation clears pending and admits players
            assertAllowed(gate, regular);
            assertFalse(gate.restricted());
        }
    }

    @Test
    void cancelledStateDoesNotAdmitPlayersUntilSqliteLoggingIsRestored() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        var state = new AtomicReference<>(countdown.withPhase(MaintenancePhase.ACTIVE, "active"));
        when(coordinator.snapshot()).thenAnswer(call -> state.get());
        when(coordinator.blocksNewJobs()).thenAnswer(call -> state.get().blocksNewJobs());
        Player regular = player(false, false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            gate.beginCancellation(true);
            state.set(state.get().withPhase(MaintenancePhase.CANCELLED, "cancelled"));
            gate.enforceOnline();
            assertTrue(gate.restricted(),
                    "Durable cancellation cannot reopen joins until SQLite query_only is OFF");
            assertDenied(gate, regular);
            gate.cancellationCompleted();
            assertFalse(gate.restricted());
            assertAllowed(gate, regular);
        }
    }

    @Test
    void cancellingAnUnexpiredCountdownDoesNotKickPlayersOrRejectLogins() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        AtomicReference<MaintenanceSnapshot> state = new AtomicReference<>(countdown);
        when(coordinator.snapshot()).thenAnswer(ignored -> state.get());
        when(coordinator.blocksNewJobs()).thenAnswer(ignored -> state.get().blocksNewJobs());
        Player regular = player(false, false);
        AtomicLong clock = new AtomicLong(NOW + 30_000L);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator, clock::get)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(regular));
            assertFalse(gate.restricted());
            gate.beginCancellation(false); // Countdown logging is still active.
            gate.enforceOnline();
            assertFalse(gate.restricted());
            assertAllowed(gate, regular);
            verify(regular, never()).kick(any(Component.class));

            // Even a failed state-save attempt must not kick on an early cancel.
            gate.cancellationFailed();
            assertFalse(gate.restricted());
            assertAllowed(gate, regular);
            verify(regular, never()).kick(any(Component.class));

            state.set(countdown.withPhase(MaintenancePhase.CANCELLED, "cancelled"));
            gate.cancellationCompleted();
            assertFalse(gate.restricted());
            assertAllowed(gate, regular);
            verify(regular, never()).kick(any(Component.class));
        }
    }

    @Test
    void cancellationCrossingCountdownDeadlineStaysGatedUntilSqliteResumes() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        AtomicReference<MaintenanceSnapshot> state = new AtomicReference<>(countdown);
        AtomicLong clock = new AtomicLong(NOW + 599_999L);
        when(coordinator.snapshot()).thenAnswer(ignored -> state.get());
        when(coordinator.blocksNewJobs()).thenAnswer(ignored -> state.get().blocksNewJobs());
        Player ordinary = player(false, false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator, clock::get)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(ordinary));
            gate.beginCancellation(false);
            assertFalse(gate.restricted(), "Cancellation must not kick before the deadline");
            verify(ordinary, never()).kick(any(Component.class));

            // A pending cancellation races with deadline activation. The
            // coordinator then publishes CANCELLED before SQLite unfreezes.
            clock.set(countdown.countdownEndsAtMillis());
            assertFalse(gate.beginActivation(countdown),
                    "An already pending cancellation must block a new freeze");
            state.set(countdown.withPhase(MaintenancePhase.CANCELLED, "cancelled"));
            gate.enforceOnline();
            assertTrue(gate.restricted(),
                    "CANCELLED alone must not admit players while unfreeze is pending");
            assertDenied(gate, ordinary);

            // A stale activation failure cannot remove the cancellation hold.
            gate.activationFailed();
            assertTrue(gate.restricted());
            gate.cancellationCompleted();
            assertFalse(gate.restricted());
            assertAllowed(gate, ordinary);

            // Late failed activation completion cannot close a finished cancel.
            gate.activationFailed();
            assertFalse(gate.restricted());
            assertAllowed(gate, ordinary);
        }
    }

    @Test
    void cancellationInFlightPreventsStartingNewActivationAfterDeadline() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        AtomicLong clock = new AtomicLong(NOW + 599_999L);
        when(coordinator.snapshot()).thenReturn(countdown);
        when(coordinator.blocksNewJobs()).thenReturn(false);
        Player regular = player(false, false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator, clock::get)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(regular));
            gate.beginCancellation(false);
            assertTrue(gate.cancellationInProgress());
            assertFalse(gate.restricted());
            clock.incrementAndGet();
            assertFalse(gate.beginActivation(countdown),
                    "Do not freeze after an early cancellation has already started");
            assertTrue(gate.restricted(), "Expired countdown still restricts joins");
            gate.cancellationCompleted();
            assertFalse(gate.cancellationInProgress());
        }
    }

    @Test
    void countdownCancellationFinishingAfterDeadlineHoldsEvenWithoutActivationCallback() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        AtomicReference<MaintenanceSnapshot> state = new AtomicReference<>(countdown);
        AtomicLong clock = new AtomicLong(NOW + 599_999L);
        when(coordinator.snapshot()).thenAnswer(ignored -> state.get());
        when(coordinator.blocksNewJobs()).thenAnswer(ignored -> state.get().blocksNewJobs());
        Player regular = player(false, false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator, clock::get)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(regular));
            gate.beginCancellation(false);
            verify(regular, never()).kick(any(Component.class));
            clock.incrementAndGet();
            state.set(countdown.withPhase(MaintenancePhase.CANCELLED, "cancelled"));
            gate.enforceOnline();
            assertTrue(gate.restricted());
            verify(regular).kick(any(Component.class));
            gate.cancellationFailed(); // SQLite could not reopen.
            assertTrue(gate.restricted());
            assertDenied(gate, regular);
            gate.cancellationCompleted(); // Subsequent safe retry.
            assertFalse(gate.restricted());
            assertAllowed(gate, regular);
        }
    }

    @Test
    void pausedSqliteWriterStillGatesPlayersEvenIfMaintenanceStateIsCancelled() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot cancelled = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT)
                .withPhase(MaintenancePhase.CANCELLED, "cancelled");
        when(coordinator.snapshot()).thenReturn(cancelled);
        when(coordinator.blocksNewJobs()).thenReturn(false);
        Player regular = player(false, false);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(regular));
            gate.beginCancellation(true); // query_only has not yet been cleared.
            assertTrue(gate.restricted());
            assertDenied(gate, regular);
            verify(regular).kick(KICK_COMPONENT);
            gate.cancellationFailed();
            assertTrue(gate.restricted());
            gate.cancellationCompleted();
            assertFalse(gate.restricted());
            assertAllowed(gate, regular);
        }
    }

    @Test
    void joinRaceAndPeriodicEnforcementHandlePermissionRevocation() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        when(coordinator.snapshot()).thenReturn(countdown.withPhase(
                MaintenancePhase.ACTIVE, "active"));
        when(coordinator.blocksNewJobs()).thenReturn(true);
        Player staff = player(false, true);
        Player ordinary = player(false, false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(staff, ordinary));
            gate.enforceOnline();
            verify(ordinary).kick(any(Component.class));
            verify(staff, never()).kick(any(Component.class));

            assertDenied(gate, ordinary);
            verify(ordinary).kick(KICK_COMPONENT);
            verify(ordinary).kick(DENY_COMPONENT);

            when(staff.hasPermission("fragguard.maintenance.bypass")).thenReturn(false);
            gate.enforceOnline();
            verify(staff).kick(any(Component.class));
            assertDenied(gate, staff);
        }
    }

    @Test
    void persistsRestrictionThroughAllMaintenanceStagesAndFailure() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        MaintenanceSnapshot countdown = MaintenanceSnapshot.scheduled(
                ADMIN, NOW, NOW + 600_000L, MaintenancePolicy.STRICT);
        var phase = new AtomicReference<>(MaintenancePhase.COUNTDOWN);
        when(coordinator.snapshot()).thenAnswer(ignored ->
                phase.get() == MaintenancePhase.COUNTDOWN ? countdown :
                        phase.get() == MaintenancePhase.CANCELLED
                                ? countdown.withPhase(MaintenancePhase.CANCELLED, "cancelled")
                                : countdown.withPhase(MaintenancePhase.ACTIVE, "active"));
        when(coordinator.blocksNewJobs()).thenAnswer(ignored ->
                phase.get().blocksNewJobs());

        Player ordinary = player(false, false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             var gate = gate(coordinator)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            assertTrue(gate.beginActivation(countdown));
            gate.activationFailed();
            assertTrue(gate.restricted(), "failed disk write must not reopen the login gate");
            assertDenied(gate, ordinary);
            for (MaintenancePhase locked : List.of(MaintenancePhase.ACTIVE,
                    MaintenancePhase.COMPACTING, MaintenancePhase.VERIFYING,
                    MaintenancePhase.READY_TO_SWAP, MaintenancePhase.FAILED)) {
                phase.set(locked);
                assertTrue(gate.restricted(), locked + " must deny access");
                assertDenied(gate, ordinary);
            }
            phase.set(MaintenancePhase.CANCELLED);
            gate.enforceOnline();
            assertFalse(gate.restricted(), "explicit cancellation reopens admissions");
            assertAllowed(gate, ordinary);
            // A successful activation/restart returns the gate to IDLE too.
            phase.set(MaintenancePhase.IDLE);
            when(coordinator.snapshot()).thenReturn(MaintenanceSnapshot.idle());
            gate.enforceOnline();
            assertAllowed(gate, ordinary);
        }
    }

    @Test
    void loginAndKickTextIsConfigurableAndCloseCancelsRevalidation() {
        MaintenanceCoordinator coordinator = mock(MaintenanceCoordinator.class);
        when(coordinator.snapshot()).thenReturn(MaintenanceSnapshot.idle());
        when(coordinator.blocksNewJobs()).thenReturn(false);
        JavaPlugin plugin = mock(JavaPlugin.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(0L), eq(20L)))
                .thenReturn(task);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            var gate = new MaintenanceAdmissionGate(plugin, coordinator, () -> NOW, KICK, DENY);
            gate.start();
            gate.start();
            verify(scheduler, times(1)).runTaskTimer(eq(plugin), any(Runnable.class),
                    eq(0L), eq(20L));
            gate.close();
            verify(task).cancel();
            assertThrows(IllegalStateException.class, gate::start);
        }
    }

    private static void assertAllowed(MaintenanceAdmissionGate gate, Player player) {
        PlayerJoinEvent join = join(player);
        long before = kickCalls(player);
        gate.onJoin(join);
        assertEquals(before, kickCalls(player), "An allowed join must not kick the player");
        verify(join, never()).joinMessage(nullable(Component.class));
    }

    private static void assertDenied(MaintenanceAdmissionGate gate, Player player) {
        PlayerJoinEvent join = join(player);
        long before = kickCalls(player);
        int priorDenials = (int) mockingDetails(player).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("kick"))
                .filter(invocation -> DENY_COMPONENT.equals(invocation.getArgument(0)))
                .count();
        gate.onJoin(join);
        assertEquals(before + 1, kickCalls(player), "Deny synchronously during the join event");
        verify(player, times(priorDenials + 1)).kick(DENY_COMPONENT);
        verify(join).joinMessage(null);
    }

    private static PlayerJoinEvent join(Player player) {
        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(player);
        return event;
    }

    private static long kickCalls(Player player) {
        return mockingDetails(player).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("kick")).count();
    }

    private static PlayerKickEvent cancelledKick(Player player, Component reason) {
        var event = new PlayerKickEvent(player, reason, Component.text("left"), PlayerKickEvent.Cause.PLUGIN);
        event.setCancelled(true);
        return event;
    }

    private static MaintenanceAdmissionGate gate(MaintenanceCoordinator coordinator) {
        return gate(coordinator, () -> NOW + 600_000L);
    }

    private static MaintenanceAdmissionGate gate(MaintenanceCoordinator coordinator,
                                                java.util.function.LongSupplier clock) {
        return new MaintenanceAdmissionGate(mock(JavaPlugin.class), coordinator, clock, KICK, DENY);
    }

    private static Player player(boolean operator, boolean delegated) {
        Player player = mock(Player.class);
        when(player.isConnected()).thenReturn(true);
        when(player.isOp()).thenReturn(operator);
        if (!operator) {
            when(player.hasPermission("fragguard.maintenance.bypass")).thenReturn(delegated);
        }
        return player;
    }
}
