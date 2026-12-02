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

package com.sk89q.worldguard.session.handler;

import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag.State;
import com.sk89q.worldguard.session.MoveType;
import com.sk89q.worldguard.session.Session;

import javax.annotation.Nullable;

/**
 * Prevents players from flying in regions where the "fly" flag is set to deny.
 */
public class FlyFlag extends FlagValueChangeHandler<State> {

    public static final Factory FACTORY = new Factory();
    public static class Factory extends Handler.Factory<FlyFlag> {
        @Override
        public FlyFlag create(Session session) {
            return new FlyFlag(session);
        }
    }

    private boolean denied;
    @Nullable
    private Boolean originalAllowFlight;

    public FlyFlag(Session session) {
        super(session, Flags.FLY);
    }

    private void update(LocalPlayer player, @Nullable State value, World world) {
        denied = value == State.DENY;
        if (denied && !getSession().getManager().hasBypass(player, world)) {
            disableFlight(player);
        } else {
            restoreFlight(player);
        }
    }

    private void disableFlight(LocalPlayer player) {
        if (originalAllowFlight == null) {
            originalAllowFlight = player.getAllowFlight();
        }
        if (player.isFlying()) {
            player.setFlying(false);
        }
        if (player.getAllowFlight()) {
            player.setAllowFlight(false);
        }
    }

    private void restoreFlight(LocalPlayer player) {
        if (originalAllowFlight != null) {
            boolean allow = originalAllowFlight;
            originalAllowFlight = null;
            if (allow && !player.getAllowFlight()) {
                player.setAllowFlight(true);
            }
        }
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
        // Re-apply in case flight was re-enabled (e.g. game mode change, /fly command)
        if (denied && (player.isFlying() || player.getAllowFlight())
                && !getSession().getManager().hasBypass(player, player.getWorld())) {
            disableFlight(player);
        }
    }

}
