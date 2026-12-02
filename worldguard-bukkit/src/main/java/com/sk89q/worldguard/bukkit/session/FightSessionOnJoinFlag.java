/*
 * WorldGuard, a suite of tools for Minecraft
 * Copyright (C) sk89q <http://www.sk89q.com>
 * Copyright (C) WorldGuard team and contributors
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public License
 * for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.sk89q.worldguard.bukkit.session;

import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.bukkit.BukkitPlayer;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag.State;
import com.sk89q.worldguard.session.MoveType;
import com.sk89q.worldguard.session.Session;
import com.sk89q.worldguard.session.handler.FlagValueChangeHandler;
import com.sk89q.worldguard.session.handler.Handler;
import io.whyzervellasskx.hyzercommons.api.HyzerCommonsAPI;
import io.whyzervellasskx.hyzercommons.api.player.fight.FightSession;
import io.whyzervellasskx.hyzercommons.api.player.fight.FightSessionService;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.ResultKt;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps a HyzerCommons fight session open for players while they are inside
 * a region with "fight-session-on-join" set to allow, and closes it as soon
 * as they leave the region.
 */
public class FightSessionOnJoinFlag extends FlagValueChangeHandler<State> {

    private static final Logger LOGGER = Logger.getLogger(FightSessionOnJoinFlag.class.getCanonicalName());

    /**
     * Duration the session is reset to on every session tick (once a second).
     * The session never runs out while the player stays in the region.
     */
    private static final Duration HOLD_DURATION = Duration.ofSeconds(10);

    public static final Factory FACTORY = new Factory();
    public static class Factory extends Handler.Factory<FightSessionOnJoinFlag> {
        @Override
        public FightSessionOnJoinFlag create(Session session) {
            return new FightSessionOnJoinFlag(session);
        }
    }

    private volatile boolean active;
    private volatile boolean pending;
    @Nullable
    private volatile FightSession fightSession;

    public FightSessionOnJoinFlag(Session session) {
        super(session, Flags.FIGHT_SESSION_ON_JOIN);
    }

    private void update(LocalPlayer player, @Nullable State value, World world) {
        boolean shouldBeActive = value == State.ALLOW && !getSession().getManager().hasBypass(player, world);
        if (shouldBeActive) {
            active = true;
            hold(player);
        } else if (active) {
            active = false;
            release(player);
        }
    }

    private void hold(LocalPlayer localPlayer) {
        FightSession current = fightSession;
        if (current != null && !current.isClosed()) {
            current.setDuration(HOLD_DURATION);
            return;
        }
        if (pending) return;

        Player player = toBukkit(localPlayer);
        FightSessionService service = service();
        if (player == null || service == null || !player.isOnline() || player.isDead()) return;

        pending = true;
        Continuation<Object> continuation = callback(result -> {
            pending = false;
            if (result instanceof FightSession created) {
                fightSession = created;
                if (active) {
                    created.setDuration(HOLD_DURATION);
                } else {
                    // Player left the region while the session was being created
                    release(localPlayer);
                }
            }
        }, "create");
        call(continuation, () -> service.createOrUpdateSession(player, HOLD_DURATION, continuation));
    }

    private void release(LocalPlayer localPlayer) {
        fightSession = null;
        Player player = toBukkit(localPlayer);
        FightSessionService service = service();
        if (player == null || service == null || !service.isInFight(player)) return;

        Continuation<Object> continuation = callback(result -> {}, "close");
        call(continuation, () -> service.closeSession(player, continuation));
    }

    @Override
    protected void onInitialValue(LocalPlayer player, ApplicableRegionSet set, State value) {
        update(player, value, player.getWorld());
    }

    @Override
    protected boolean onSetValue(LocalPlayer player, Location from, Location to, ApplicableRegionSet toSet, State currentValue, State lastValue, MoveType moveType) {
        update(player, currentValue, (World) to.getExtent());
        return true;
    }

    @Override
    protected boolean onAbsentValue(LocalPlayer player, Location from, Location to, ApplicableRegionSet toSet, State lastValue, MoveType moveType) {
        update(player, null, (World) to.getExtent());
        return true;
    }

    @Override
    public void tick(LocalPlayer player, ApplicableRegionSet set) {
        // Keep the session alive and re-create it if it ended (e.g. after death and respawn inside)
        if (active) {
            hold(player);
        }
    }

    @Nullable
    private static Player toBukkit(LocalPlayer player) {
        return player instanceof BukkitPlayer bukkitPlayer ? bukkitPlayer.getPlayer() : null;
    }

    @Nullable
    private static FightSessionService service() {
        try {
            return HyzerCommonsAPI.Companion.getInstance().getFightSessionService();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Bridges a Kotlin suspend call into a fire-and-forget Java callback.
     */
    private Continuation<Object> callback(Consumer<Object> onResult, String action) {
        return new Continuation<>() {
            @NotNull
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(@NotNull Object result) {
                if (result instanceof kotlin.Result.Failure failure) {
                    pending = false;
                    LOGGER.log(Level.FINE, "Failed to " + action + " fight session", failure.exception);
                    return;
                }
                onResult.accept(result);
            }
        };
    }

    /**
     * Invokes a suspend function and completes the continuation itself when the call
     * returned without suspending (Kotlin does not resume the continuation in that case).
     */
    private static void call(Continuation<Object> continuation, Supplier<Object> invocation) {
        Object returned;
        try {
            returned = invocation.get();
        } catch (Throwable t) {
            continuation.resumeWith(ResultKt.createFailure(t));
            return;
        }
        if (returned != IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
            continuation.resumeWith(returned);
        }
    }

}
