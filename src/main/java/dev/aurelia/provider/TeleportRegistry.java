package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Priority-ordered, exception-isolated registry aggregating {@link TeleportProvider} instances.
 * Uses {@link java.util.logging.Logger} so offline JUnit tests run without SLF4J on the classpath.
 */
public final class TeleportRegistry {

    private static final Logger LOGGER = Logger.getLogger("aurelia-teleport");

    private final CopyOnWriteArrayList<TeleportProvider> providers = new CopyOnWriteArrayList<>();

    public TeleportRegistry() {
    }

    /**
     * Registers or replaces a {@link TeleportProvider} by {@link TeleportProvider#id()}, sorted
     * by descending priority then ascending ID.
     */
    public synchronized void register(TeleportProvider provider) {
        Objects.requireNonNull(provider, "provider");
        providers.removeIf(existing -> existing.id().equals(provider.id()));
        List<TeleportProvider> sorted = new ArrayList<>(providers);
        sorted.add(provider);
        sorted.sort(Comparator.comparingInt(TeleportProvider::priority).reversed()
                .thenComparing(TeleportProvider::id));
        providers.clear();
        providers.addAll(sorted);
    }

    public synchronized boolean unregister(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            return false;
        }
        return providers.removeIf(existing -> existing.id().equals(providerId));
    }

    public boolean isEmpty() {
        return providers.isEmpty();
    }

    public List<TeleportProvider> providers() {
        return List.copyOf(providers);
    }

    public List<String> providerIds() {
        List<String> ids = new ArrayList<>(providers.size());
        for (TeleportProvider provider : providers) {
            ids.add(provider.id());
        }
        return List.copyOf(ids);
    }

    /**
     * Lists destinations across all registered providers (or a single requested provider),
     * isolating any provider exception.
     */
    public List<TeleportProvider.TeleportDestination> listDestinations(
            SyntheticPlayer player,
            @Nullable String providerFilter
    ) {
        if (providers.isEmpty()) {
            return List.of();
        }
        String normalizedFilter = providerFilter == null || providerFilter.isBlank()
                ? null
                : providerFilter.trim().toLowerCase(Locale.ROOT);
        List<TeleportProvider.TeleportDestination> result = new ArrayList<>();
        for (TeleportProvider provider : providers) {
            if (normalizedFilter != null && !provider.id().toLowerCase(Locale.ROOT).equals(normalizedFilter)) {
                continue;
            }
            try {
                List<TeleportProvider.TeleportDestination> items = provider.listDestinations(player);
                if (items != null) {
                    result.addAll(items);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "TeleportProvider '" + provider.id() + "' threw during listDestinations; isolating failure", t);
            }
        }
        return List.copyOf(result);
    }

    /**
     * Dispatches a teleport request either to an explicit provider or to the highest-priority
     * provider that accepts the request via {@link TeleportProvider#canTeleport}.
     */
    public TeleportProvider.TeleportResult teleport(
            SyntheticPlayer player,
            TeleportProvider.TeleportRequest request
    ) {
        Objects.requireNonNull(request, "request");
        if (providers.isEmpty()) {
            return TeleportProvider.TeleportResult.failure(
                    "no_teleport_provider",
                    "No teleport providers are registered.",
                    null,
                    request.destinationId()
            );
        }

        String requestedProvider = request.providerId() != null && !request.providerId().isBlank()
                ? request.providerId().trim().toLowerCase(Locale.ROOT)
                : null;

        if (requestedProvider != null) {
            TeleportProvider match = null;
            for (TeleportProvider provider : providers) {
                if (provider.id().toLowerCase(Locale.ROOT).equals(requestedProvider)) {
                    match = provider;
                    break;
                }
            }
            if (match == null) {
                return TeleportProvider.TeleportResult.failure(
                        "provider_not_found",
                        "Requested teleport provider '" + requestedProvider + "' is not registered.",
                        requestedProvider,
                        request.destinationId()
                );
            }
            return attemptProvider(match, player, request);
        }

        TeleportProvider.TeleportResult firstSpecificFailure = null;
        for (TeleportProvider provider : providers) {
            TeleportProvider.TeleportResult attempt = attemptProvider(provider, player, request);
            if (attempt.ok()) {
                return attempt;
            }
            if (firstSpecificFailure == null && !"destination_not_found".equals(attempt.code())
                    && !"unsupported_request".equals(attempt.code())) {
                firstSpecificFailure = attempt;
            }
        }

        if (firstSpecificFailure != null) {
            return firstSpecificFailure;
        }
        return TeleportProvider.TeleportResult.failure(
                "destination_not_found",
                "No registered teleport provider matched the requested destination.",
                null,
                request.destinationId() != null ? request.destinationId() : request.name()
        );
    }

    private static TeleportProvider.TeleportResult attemptProvider(
            TeleportProvider provider,
            SyntheticPlayer player,
            TeleportProvider.TeleportRequest request
    ) {
        TeleportProvider.TeleportCheck check;
        try {
            check = provider.canTeleport(player, request);
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING,
                    "TeleportProvider '" + provider.id() + "' threw during canTeleport; isolating failure", t);
            return TeleportProvider.TeleportResult.failure(
                    "provider_error",
                    "Teleport provider '" + provider.id() + "' failed during eligibility check: " + t.getClass().getSimpleName(),
                    provider.id(),
                    request.destinationId()
            );
        }
        if (check == null || !check.allowed()) {
            String code = check != null ? check.code() : "teleport_unavailable";
            String message = check != null ? check.message() : "Provider declined teleport request.";
            return TeleportProvider.TeleportResult.failure(code, message, provider.id(), request.destinationId());
        }
        try {
            TeleportProvider.TeleportResult result = provider.executeTeleport(player, request);
            if (result == null) {
                return TeleportProvider.TeleportResult.failure(
                        "provider_error",
                        "Teleport provider '" + provider.id() + "' returned no result.",
                        provider.id(),
                        request.destinationId()
                );
            }
            return result;
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING,
                    "TeleportProvider '" + provider.id() + "' threw during executeTeleport; isolating failure", t);
            return TeleportProvider.TeleportResult.failure(
                    "provider_error",
                    "Teleport provider '" + provider.id() + "' failed: " + t.getClass().getSimpleName(),
                    provider.id(),
                    request.destinationId()
            );
        }
    }

    // --- Pure-Java offline test hooks ---

    synchronized void registerOfflineForTest(
            String id,
            int priority,
            Supplier<List<TeleportProvider.TeleportDestination>> listFn,
            Function<TeleportProvider.TeleportRequest, TeleportProvider.TeleportCheck> canFn,
            Function<TeleportProvider.TeleportRequest, TeleportProvider.TeleportResult> executeFn
    ) {
        register(new TeleportProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public List<TeleportDestination> listDestinations(SyntheticPlayer player) {
                return listFn.get();
            }

            @Override
            public TeleportCheck canTeleport(SyntheticPlayer player, TeleportRequest request) {
                return canFn.apply(request);
            }

            @Override
            public TeleportResult executeTeleport(SyntheticPlayer player, TeleportRequest request) {
                return executeFn.apply(request);
            }
        });
    }

    List<TeleportProvider.TeleportDestination> listDestinationsOfflineForTest(@Nullable String providerFilter) {
        return listDestinations(null, providerFilter);
    }

    TeleportProvider.TeleportResult teleportOfflineForTest(TeleportProvider.TeleportRequest request) {
        return teleport(null, request);
    }
}
