package com.pvpbot;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;

/**
 * Grid formation maths shared by /pvpbot stop and /pvpbot follow.
 * The grid is as square as possible: 1 bot = 1x1, 2 = 1x2, 4 = 2x2, 9 = 3x3, 16 = 4x4 ... without any limit.
 * Bots are numbered row by row (row 0 is the row next to the player).
 */
public final class Formation {
    /** Blocks between two neighbouring bots (sideways and front/back). */
    public static final double SPACING = 2.0D;

    private static final Map<UUID, State> STATES = new HashMap<>();

    private static final class State {
        boolean init;
        double x;
        double z;
        float heading;
        long tick = -1L;
    }

    private Formation() {
    }

    /** Bots per row. */
    public static int cols(int count) {
        return Math.max(1, (int) Math.ceil(Math.sqrt(Math.max(count, 1))));
    }

    public static int rows(int count) {
        int cols = cols(count);
        return Math.max(1, (int) Math.ceil(Math.max(count, 1) / (double) cols));
    }

    /** Returns {sideways offset in blocks (0 = centre), row number}. The last, shorter row is centred. */
    public static double[] offset(int index, int count) {
        int cols = cols(count);
        int row = index / cols;
        int col = index % cols;
        int rowSize = Math.max(1, Math.min(cols, count - row * cols));
        return new double[] {(col - (rowSize - 1) / 2.0D) * SPACING, row};
    }

    /** Forget the heading of a commander (the next follow order starts with the way they are looking). */
    public static void reset(Player commander) {
        STATES.remove(commander.getUUID());
    }

    /**
     * The direction the followers treat as "forward": the way the commander looked when the order was given, then
     * the direction they walk in (updated every 2 blocks of walking, so the formation does not spin around while the
     * commander just turns the camera). Every bot gets the same value in the same tick.
     */
    public static float heading(Player commander) {
        State s = STATES.computeIfAbsent(commander.getUUID(), k -> new State());
        long now = commander.level().getGameTime();
        if (s.tick != now) {
            s.tick = now;
            if (!s.init) {
                s.init = true;
                s.x = commander.getX();
                s.z = commander.getZ();
                s.heading = commander.getYRot();
            } else {
                double dx = commander.getX() - s.x;
                double dz = commander.getZ() - s.z;
                if (dx * dx + dz * dz > 4.0D) {
                    s.heading = (float) (Mth.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
                    s.x = commander.getX();
                    s.z = commander.getZ();
                }
            }
        }
        return s.heading;
    }
}
