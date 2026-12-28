package fake.bigreactors;

import java.util.Optional;

/**
 * Fake modded {@code BlockEntity} exposing a 1-hop {@link Optional}-wrapped controller.
 */
public class FakeReactorBlockEntity {

    private final FakeReactorController controller;
    private boolean directActive = false;

    public FakeReactorBlockEntity(FakeReactorController controller) {
        this.controller = controller;
    }

    public Optional<FakeReactorController> getMultiblockController() {
        return Optional.ofNullable(controller);
    }

    public String getStatusText() {
        return controller != null && controller.isActive() ? "ONLINE" : "OFFLINE";
    }

    public void setActiveDirect(boolean active) {
        this.directActive = active;
    }

    public boolean isDirectActive() {
        return directActive;
    }
}
