package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thin category provider interface for proprietary non-slot upgrade interfaces
 * (such as Sophisticated Backpack filter/toggle screens, Draconic Evolution's modular grid,
 * or the MekaSuit Modification Table). Standard slot-based upgrades are handled generically by
 * {@code ContainerInspector} without requiring an adapter.
 */
public interface UpgradeUiProvider {

    /**
     * Unique stable provider identifier (e.g., {@code draconic_evolution}, {@code mekanism}).
     */
    String id();

    /**
     * Target NeoForge mod ID owning this proprietary UI.
     */
    String modId();

    /**
     * Higher priority providers are checked first when multiple providers match a target.
     */
    default int priority() {
        return 0;
    }

    /**
     * Returns {@code true} if this provider handles proprietary UI configuration for {@code stack}.
     */
    boolean supportsItem(ItemStack stack);

    /**
     * Returns {@code true} if this provider handles proprietary UI configuration for {@code blockEntity}.
     */
    boolean supportsBlockEntity(BlockEntity blockEntity);

    /**
     * Reads structured state from the proprietary upgrade UI.
     */
    UpgradeUiSnapshot inspectUi(SyntheticPlayer player, UpgradeUiTarget target);

    /**
     * Applies a named configuration action (toggle, filter update, module placement) inside the UI.
     */
    UpgradeUiActionResult applyUiAction(
            SyntheticPlayer player,
            UpgradeUiTarget target,
            String action,
            Map<String, Object> params
    );

    record UpgradeUiTarget(
            @Nullable ItemStack itemStack,
            @Nullable BlockEntity blockEntity,
            @Nullable BlockPos pos,
            @Nullable String dimension,
            @Nullable Integer inventorySlot
    ) {
    }

    record UpgradeUiSnapshot(
            boolean ok,
            String providerId,
            String title,
            Map<String, Object> controls,
            String message
    ) {
    }

    record UpgradeUiActionResult(
            boolean ok,
            String code,
            String message,
            Map<String, Object> details
    ) {
    }

    /**
     * Exception-isolated registry for optional {@link UpgradeUiProvider} adapters.
     */
    final class Registry {

        private static final Logger LOGGER = Logger.getLogger("aurelia-upgrade-ui");
        private final CopyOnWriteArrayList<UpgradeUiProvider> providers = new CopyOnWriteArrayList<>();

        public synchronized void register(UpgradeUiProvider provider) {
            Objects.requireNonNull(provider, "provider");
            providers.removeIf(existing -> existing.id().equals(provider.id()));
            List<UpgradeUiProvider> sorted = new ArrayList<>(providers);
            sorted.add(provider);
            sorted.sort(Comparator.comparingInt(UpgradeUiProvider::priority).reversed()
                    .thenComparing(UpgradeUiProvider::id));
            providers.clear();
            providers.addAll(sorted);
        }

        public List<UpgradeUiProvider> providers() {
            return List.copyOf(providers);
        }

        public List<String> providerIds() {
            List<String> ids = new ArrayList<>(providers.size());
            for (UpgradeUiProvider provider : providers) {
                ids.add(provider.id());
            }
            return List.copyOf(ids);
        }

        public List<String> matchingProviderIds(@Nullable BlockEntity blockEntity) {
            if (blockEntity == null || providers.isEmpty()) {
                return List.of();
            }
            List<String> matched = new ArrayList<>();
            for (UpgradeUiProvider provider : providers) {
                try {
                    if (provider.supportsBlockEntity(blockEntity)) {
                        matched.add(provider.id());
                    }
                } catch (Throwable t) {
                    LOGGER.log(Level.WARNING,
                            "UpgradeUiProvider '" + provider.id() + "' threw during supportsBlockEntity; ignoring", t);
                }
            }
            return List.copyOf(matched);
        }

        public List<String> matchingProviderIds(@Nullable ItemStack stack) {
            if (stack == null || stack.isEmpty() || providers.isEmpty()) {
                return List.of();
            }
            List<String> matched = new ArrayList<>();
            for (UpgradeUiProvider provider : providers) {
                try {
                    if (provider.supportsItem(stack)) {
                        matched.add(provider.id());
                    }
                } catch (Throwable t) {
                    LOGGER.log(Level.WARNING,
                            "UpgradeUiProvider '" + provider.id() + "' threw during supportsItem; ignoring", t);
                }
            }
            return List.copyOf(matched);
        }
    }
}
