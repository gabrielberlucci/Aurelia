package dev.aurelia.adapter.ftb;

import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.safety.SafetyGuard;
import dev.ftb.mods.ftbchunks.api.ChunkTeamData;
import dev.ftb.mods.ftbchunks.api.ClaimedChunk;
import dev.ftb.mods.ftbchunks.api.ClaimedChunkManager;
import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftbchunks.api.Protection;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;

import java.util.List;

/**
 * Optional FTB Chunks adapter loaded strictly when {@code ModList.get().isLoaded("ftbchunks")}.
 * Evaluates chunk claim ownership and FTB Teams ally permissions for {@link SafetyGuard}.
 */
public final class FtbChunksAdapter implements MuseModAdapter, MuseModAdapter.ChunkClaimProvider {

    public static final String ADAPTER_ID = "ftbchunks";
    public static final String TARGET_MOD_ID = "ftbchunks";

    @Override
    public String id() {
        return ADAPTER_ID;
    }

    @Override
    public String modId() {
        return TARGET_MOD_ID;
    }

    @Override
    public List<String> capabilities() {
        return List.of("chunk_claim_check", "ally_permission_check", "interaction_protection");
    }

    @Override
    public SafetyGuard.ClaimDecision checkBlockPermission(
            ServerPlayer actor,
            ServerLevel level,
            BlockPos pos,
            boolean interactOnly
    ) {
        if (actor == null || level == null || pos == null) {
            return SafetyGuard.ClaimDecision.unclaimed();
        }
        FTBChunksAPI.API api = FTBChunksAPI.api();
        if (api == null || !api.isManagerLoaded()) {
            return SafetyGuard.ClaimDecision.unclaimed();
        }

        ClaimedChunkManager manager = api.getManager();
        ClaimedChunk claimed = manager.getChunk(new ChunkDimPos(level, pos));
        if (claimed == null) {
            return SafetyGuard.ClaimDecision.unclaimed();
        }

        ChunkTeamData teamData = claimed.getTeamData();
        String ownerName = teamData != null && teamData.getTeam() != null
                ? teamData.getTeam().getShortName()
                : "unknown";

        Protection protection = interactOnly ? Protection.INTERACT_BLOCK : Protection.EDIT_BLOCK;
        boolean prevented = manager.shouldPreventInteraction(actor, InteractionHand.MAIN_HAND, pos, protection, null);
        if (prevented) {
            return SafetyGuard.ClaimDecision.deniedClaim(ownerName, "ftbchunks_foreign_claim");
        }

        boolean isMember = teamData != null && teamData.isTeamMember(actor.getUUID());
        boolean isAlly = teamData != null && teamData.isAlly(actor.getUUID());
        String reason = isMember ? "team_member" : (isAlly ? "team_ally" : "allowed");
        return SafetyGuard.ClaimDecision.allowedClaim(ownerName, reason);
    }
}
