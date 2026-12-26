package dev.aurelia.client;

import dev.aurelia.AureliaMod;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dist-isolated optional client entrypoint for Aurelia.
 * Client-only features (anti-pause, HUD status, ghost preview, vision capture) attach here in later milestones.
 */
@Mod(value = AureliaMod.MOD_ID, dist = Dist.CLIENT)
public final class AureliaClientMod {

    private static final Logger LOGGER = LoggerFactory.getLogger(AureliaMod.MOD_ID + "-client");

    public AureliaClientMod() {
        LOGGER.info("Aurelia {} client module initialized", AureliaMod.MOD_VERSION);
    }
}
