package fake.bigreactors;

import java.io.File;

/**
 * Fake modded multiblock reactor controller placed under {@code fake.bigreactors}
 * (NOT {@code dev.aurelia.*}) so {@code ModApiPolicyTest} tests the real production blocklist.
 */
public class FakeReactorController implements IReactorControl {

    public enum Side {
        NORTH, SOUTH, EAST, WEST
    }

    public enum Mode {
        INPUT, OUTPUT, DISABLED
    }

    private boolean active = false;
    private int controlRodInsertion = 50;
    private int energyStored = 12000;
    private Side lastSide;
    private Mode lastMode;

    @Override
    public void setActive(boolean active) {
        this.active = active;
    }

    @Override
    public boolean isActive() {
        return active;
    }

    public void setAllControlRodInsertion(int insertion) {
        this.controlRodInsertion = Math.clamp(insertion, 0, 100);
    }

    public int getControlRodInsertion() {
        return controlRodInsertion;
    }

    public void setSideMode(Side side, Mode mode) {
        this.lastSide = side;
        this.lastMode = mode;
    }

    public String getSideSummary() {
        return (lastSide == null ? "none" : lastSide.name()) + ":" + (lastMode == null ? "none" : lastMode.name());
    }

    public int getEnergyStored() {
        return energyStored;
    }

    public void setEnergyStored(int energyStored) {
        this.energyStored = energyStored;
    }

    public void getAndClearBuffer() {
        // Destructive getter name — must NOT be classified as read-only
    }

    public int getAndSetCounter(int x) {
        return x;
    }

    public ClassLoader getDangerousLoader() {
        return getClass().getClassLoader();
    }

    public Runtime getDangerousRuntime() {
        return Runtime.getRuntime();
    }

    public void acceptRawObject(Object o) {
        // Must be filtered out
    }

    public void acceptFile(File f) {
        // Must be filtered out
    }
}
