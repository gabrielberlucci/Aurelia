package dev.aurelia.adapter.ftb;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.ftb.mods.ftbteams.api.FTBTeamsAPI;
import dev.ftb.mods.ftbteams.api.Team;
import dev.ftb.mods.ftbteams.api.TeamManager;
import dev.ftb.mods.ftbteams.data.PartyTeam;
import dev.ftb.mods.ftbteams.data.TeamManagerImpl;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;

/**
 * Optional FTB Teams adapter loaded strictly when {@code ModList.get().isLoaded("ftbteams")}.
 * Automatically ensures the host/nearest real player has an FTB Teams party, invites Muse's
 * fixed UUID, and joins the shared party on {@code join_world} (or when the real player logs in).
 */
public final class FtbTeamsAdapter implements MuseModAdapter {

    public static final String ADAPTER_ID = "ftbteams";
    public static final String TARGET_MOD_ID = "ftbteams";
    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-ftbteams");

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
        return List.of("party_auto_create", "party_auto_invite", "party_auto_join");
    }

    @Override
    public void onCompanionJoin(SyntheticPlayer companion, MinecraftServer server) {
        ServerPlayer host = findHostOrNearestRealPlayer(companion, server);
        if (host == null) {
            LOGGER.debug("FtbTeamsAdapter: no real player online yet; deferring party sync until a player logs in");
            return;
        }
        ensureSharedParty(host, companion);
    }

    @Override
    public void onRealPlayerJoin(ServerPlayer realPlayer, SyntheticPlayer companion, MinecraftServer server) {
        if (realPlayer == null || realPlayer instanceof SyntheticPlayer || companion == null) {
            return;
        }
        ensureSharedParty(realPlayer, companion);
    }

    private void ensureSharedParty(ServerPlayer host, SyntheticPlayer companion) {
        FTBTeamsAPI.API api = FTBTeamsAPI.api();
        if (!api.isManagerLoaded()) {
            LOGGER.debug("FtbTeamsAdapter: FTB Teams manager is not loaded yet");
            return;
        }

        TeamManager manager = api.getManager();
        if (manager.arePlayersInSameTeam(host.getUUID(), companion.getUUID())) {
            LOGGER.debug(
                    "FtbTeamsAdapter: {} and {} are already in the same FTB Team",
                    companion.companionUsername(),
                    host.getGameProfile().getName()
            );
            return;
        }

        // Ensure both players have known PlayerTeam entries registered in FTB Teams
        ensurePlayerRegistered(manager, host);
        ensurePlayerRegistered(manager, companion);

        Optional<Team> companionTeamOpt = manager.getTeamForPlayer(companion);
        if (companionTeamOpt.isPresent() && companionTeamOpt.get().isPartyTeam()) {
            LOGGER.info(
                    "FtbTeamsAdapter: {} is already a member of party '{}'; skipping auto-join into {}'s team",
                    companion.companionUsername(),
                    companionTeamOpt.get().getShortName(),
                    host.getGameProfile().getName()
            );
            return;
        }

        PartyTeam targetParty = resolveOrCreateHostParty(manager, host);
        if (targetParty == null) {
            return;
        }

        ServerPlayer inviter = findAuthorizedInviter(targetParty, host);
        if (inviter == null) {
            LOGGER.warn(
                    "FtbTeamsAdapter: no online officer/owner in party '{}' to invite {}",
                    targetParty.getShortName(),
                    companion.companionUsername()
            );
            return;
        }

        try {
            targetParty.invite(inviter, List.of(companion.getGameProfile()));
            targetParty.join(companion);
            LOGGER.info(
                    "FtbTeamsAdapter: {} automatically joined FTB Teams party '{}' with {}",
                    companion.companionUsername(),
                    targetParty.getShortName(),
                    host.getGameProfile().getName()
            );
        } catch (CommandSyntaxException e) {
            LOGGER.warn(
                    "FtbTeamsAdapter: could not invite/join {} into party '{}': {}",
                    companion.companionUsername(),
                    targetParty.getShortName(),
                    e.getMessage()
            );
        }
    }

    private static void ensurePlayerRegistered(TeamManager manager, ServerPlayer player) {
        if (manager.getTeamForPlayer(player).isPresent()) {
            return;
        }
        if (manager instanceof TeamManagerImpl impl) {
            impl.playerLoggedIn(player, player.getUUID(), player.getGameProfile().getName());
        }
    }

    @Nullable
    private static PartyTeam resolveOrCreateHostParty(TeamManager manager, ServerPlayer host) {
        Optional<Team> existing = manager.getTeamForPlayer(host);
        if (existing.isPresent() && existing.get() instanceof PartyTeam existingParty) {
            return existingParty;
        }

        String partyName = host.getGameProfile().getName() + "'s Party";
        try {
            Team created = manager.createPartyTeam(host, partyName, "Aurelia co-op party", null);
            if (created instanceof PartyTeam partyTeam) {
                LOGGER.info(
                        "FtbTeamsAdapter: created FTB Teams party '{}' for {}",
                        partyTeam.getShortName(),
                        host.getGameProfile().getName()
                );
                return partyTeam;
            }
            LOGGER.warn("FtbTeamsAdapter: createPartyTeam returned unexpected team type {}", created.getClass().getName());
            return null;
        } catch (CommandSyntaxException e) {
            LOGGER.warn(
                    "FtbTeamsAdapter: failed to create party '{}' for {}: {}",
                    partyName,
                    host.getGameProfile().getName(),
                    e.getMessage()
            );
            return null;
        }
    }

    @Nullable
    private static ServerPlayer findAuthorizedInviter(PartyTeam party, ServerPlayer preferredHost) {
        if (party.getRankForPlayer(preferredHost.getUUID()).isOfficerOrBetter()) {
            return preferredHost;
        }
        for (ServerPlayer member : party.getOnlineMembers()) {
            if (!(member instanceof SyntheticPlayer) && party.getRankForPlayer(member.getUUID()).isOfficerOrBetter()) {
                return member;
            }
        }
        return null;
    }

    @Nullable
    private static ServerPlayer findHostOrNearestRealPlayer(SyntheticPlayer companion, MinecraftServer server) {
        ServerPlayer nearestSameLevel = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ServerPlayer player : companion.serverLevel().players()) {
            if (player == companion || player instanceof SyntheticPlayer) {
                continue;
            }
            double distSq = companion.distanceToSqr(player);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                nearestSameLevel = player;
            }
        }
        if (nearestSameLevel != null) {
            return nearestSameLevel;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player != companion && !(player instanceof SyntheticPlayer)) {
                return player;
            }
        }
        return null;
    }
}
