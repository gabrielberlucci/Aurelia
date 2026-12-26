package dev.aurelia.bridge;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Abstracts marshaling world-touching work onto the Minecraft server thread.
 * Allows HTTP handlers to be unit-tested offline with a fake executor.
 */
public interface ServerExecutor {

    /**
     * Submits a task to run on the server thread and returns a future for its result.
     */
    <T> CompletableFuture<T> submit(Supplier<T> task);

    /**
     * Maximum time in milliseconds callers should wait for submitted work to finish.
     */
    long timeoutMs();

    /**
     * Creates a {@link ServerExecutor} backed by any executor (e.g., {@code MinecraftServer::execute}).
     */
    static ServerExecutor of(Executor executor, long timeoutMs) {
        return new ServerExecutor() {
            @Override
            public <T> CompletableFuture<T> submit(Supplier<T> task) {
                return CompletableFuture.supplyAsync(task, executor);
            }

            @Override
            public long timeoutMs() {
                return timeoutMs;
            }
        };
    }

    /**
     * Creates a synchronous executor for offline tests.
     */
    static ServerExecutor direct(long timeoutMs) {
        return of(Runnable::run, timeoutMs);
    }
}
