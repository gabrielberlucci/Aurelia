package dev.aurelia.adapter;

import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/**
 * Pluggable integration contract for optional third-party mod adapters.
 * Every implementation is loaded strictly under {@code ModList.get().isLoaded(modId())}
 * and invoked with exception isolation by {@link AdapterRegistry}.
 */
public interface MuseModAdapter {

    /**
     * Unique stable adapter identifier exposed by {@code GET /adapters/list}.
     */
    String id();

    /**
     * Target NeoForge mod ID guarded via {@code ModList.get().isLoaded(modId())}.
     */
    String modId();

    /**
     * Short capability tags advertised by this adapter (e.g., {@code party_auto_join}).
     */
    List<String> capabilities();

    /**
     * Called on the server thread after Muse joins the world.
     */
    default void onCompanionJoin(SyntheticPlayer companion, MinecraftServer server) {
    }

    /**
     * Called on the server thread just before Muse leaves the world.
     */
    default void onCompanionLeave(SyntheticPlayer companion, MinecraftServer server) {
    }

    /**
     * Called on the server thread when a real player logs in while Muse is already online.
     */
    default void onRealPlayerJoin(ServerPlayer realPlayer, SyntheticPlayer companion, MinecraftServer server) {
    }

    /**
     * Optional capability implemented by chunk-claim protection adapters (such as FTB Chunks).
     */
    interface ChunkClaimProvider {
        SafetyGuard.ClaimDecision checkBlockPermission(
                ServerPlayer actor,
                ServerLevel level,
                BlockPos pos,
                boolean interactOnly
        );
    }
}
