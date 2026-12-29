package dev.aurelia.combat;

/**
 * Pure-Java tactical combat decision helper (no Minecraft/NeoForge dependencies) so mode selection,
 * dead-zone fallback, bow-charge hysteresis, and vertical jump-reach can be unit-tested offline.
 */
public final class CombatTactics {

    public static final double MELEE_REACH = 3.6;
    public static final double RANGED_MIN_DISTANCE = 5.5;
    public static final double RANGED_ELEVATION_DELTA_Y = 1.8;
    public static final int UNREACHABLE_MELEE_TICKS_THRESHOLD = 15;
    public static final double BOW_ABORT_DELTA_Y = 1.5;
    public static final double JUMP_REACH_MIN_DELTA_Y = 0.6;
    public static final double JUMP_REACH_MAX_DELTA_Y = 2.2;
    public static final int TARGET_LOST_GRACE_TICKS = 20;
    public static final int REENGAGE_COOLDOWN_TICKS = 20;
    public static final double DISENGAGE_RADIUS_MARGIN = 2.0;

    private CombatTactics() {
    }

    /**
     * Decides whether the companion should engage with a ranged weapon (bow/crossbow) on the current tick.
     *
     * @param dist                  3D distance to the target
     * @param deltaY                vertical offset ({@code target.getY() - companion.getY()})
     * @param hasLineOfSight        whether the companion currently has line of sight to the target
     * @param hasUsableRanged       whether a usable bow or crossbow with ammo is available
     * @param projectileImmune      whether the target is immune to projectiles (e.g., powered Wither Phase 2)
     * @param bowCharging           whether the companion is currently drawing a bow/crossbow
     * @param unreachableMeleeTicks consecutive ticks spent in melee branch out of reach with line of sight
     * @return {@code true} to use ranged combat, {@code false} to use melee combat
     */
    public static boolean shouldUseRanged(
            double dist,
            double deltaY,
            boolean hasLineOfSight,
            boolean hasUsableRanged,
            boolean projectileImmune,
            boolean bowCharging,
            int unreachableMeleeTicks
    ) {
        if (!hasLineOfSight || !hasUsableRanged || projectileImmune) {
            return false;
        }
        if (bowCharging) {
            return !(dist <= MELEE_REACH && deltaY <= BOW_ABORT_DELTA_Y);
        }
        if (dist > RANGED_MIN_DISTANCE) {
            return true;
        }
        return dist > MELEE_REACH
                && (deltaY > RANGED_ELEVATION_DELTA_Y || unreachableMeleeTicks >= UNREACHABLE_MELEE_TICKS_THRESHOLD);
    }

    /**
     * Decides whether the companion should jump during melee combat to reach a moderately elevated target.
     *
     * @param horizDist horizontal distance to the target
     * @param deltaY    vertical offset ({@code target.getY() - companion.getY()})
     * @param onGround  whether the companion is currently on the ground
     * @return {@code true} when a jump-attack can help close the vertical gap
     */
    public static boolean shouldJumpForMeleeReach(double horizDist, double deltaY, boolean onGround) {
        return onGround
                && horizDist <= MELEE_REACH
                && deltaY > JUMP_REACH_MIN_DELTA_Y
                && deltaY <= JUMP_REACH_MAX_DELTA_Y;
    }

    /**
     * Decides whether a candidate entity qualifies as a fresh combat threat.
     * Direct attackers and mobs actively targeting the companion always engage for self-defense;
     * passive hostiles and mobs targeting real players require {@code autoCombat}, no active
     * re-engage cooldown, and line of sight.
     */
    public static boolean shouldConsiderThreat(
            boolean recentAttacker,
            boolean targetingCompanion,
            boolean targetingRealPlayer,
            boolean isHostile,
            boolean autoCombat,
            boolean hasLineOfSight,
            boolean onReengageCooldown
    ) {
        return shouldConsiderThreat(
                recentAttacker,
                targetingCompanion,
                targetingRealPlayer,
                isHostile,
                autoCombat,
                hasLineOfSight,
                hasLineOfSight,
                onReengageCooldown
        );
    }

    /**
     * Collider-aware threat qualification: prevents glass/fence/wall-occluded entities (which pass
     * visual line-of-sight through transparent glass or bars) from triggering combat or phantom
     * retreat unless they directly attacked the companion.
     */
    public static boolean shouldConsiderThreat(
            boolean recentAttacker,
            boolean targetingCompanion,
            boolean targetingRealPlayer,
            boolean isHostile,
            boolean autoCombat,
            boolean hasLineOfSight,
            boolean physicallyClear,
            boolean onReengageCooldown
    ) {
        if (recentAttacker) {
            return true;
        }
        if (targetingCompanion) {
            return physicallyClear || !hasLineOfSight;
        }
        if (!autoCombat || onReengageCooldown) {
            return false;
        }
        return (isHostile || targetingRealPlayer) && hasLineOfSight && physicallyClear;
    }

    /**
     * Decides whether an entity should contribute to survival retreat / phantom-fear checks.
     * Excludes mobs sealed behind solid glass, walls, or fences as well as passive/neutral
     * modded {@code Enemy} entities that are neither targeting the companion/owner nor actively
     * aggressive/swelling.
     */
    public static boolean shouldContributeToSurvivalRetreat(
            boolean recentAttacker,
            boolean targetingCompanion,
            boolean targetingRealPlayer,
            boolean isHostile,
            boolean activelyHostile,
            boolean swellingCreeper,
            boolean physicallyClear
    ) {
        if (!physicallyClear) {
            return recentAttacker;
        }
        if (recentAttacker || targetingCompanion || targetingRealPlayer || swellingCreeper) {
            return true;
        }
        return isHostile && activelyHostile;
    }

    /**
     * Decides whether the currently engaged target should be retained for hysteresis despite
     * temporary line-of-sight loss or minor radius-boundary jitter.
     */
    public static boolean shouldKeepCurrentTarget(
            boolean combatActive,
            boolean isCurrentTarget,
            double dist,
            double combatRadius,
            boolean hasLineOfSight,
            int targetLostLosTicks
    ) {
        if (!combatActive || !isCurrentTarget) {
            return false;
        }
        if (dist > combatRadius + DISENGAGE_RADIUS_MARGIN) {
            return false;
        }
        return hasLineOfSight || targetLostLosTicks < TARGET_LOST_GRACE_TICKS;
    }
}
