package dev.aurelia.modapi;

import fake.bigreactors.FakeReactorBlockEntity;
import fake.bigreactors.FakeReactorController;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.Socket;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModApiPolicyTest {

    @Test
    void rejectsBlockedPackagesAndDangerousTypes() {
        assertFalse(ModApiPolicy.isAllowedModClass(Object.class));
        assertFalse(ModApiPolicy.isAllowedModClass(Class.class));
        assertFalse(ModApiPolicy.isAllowedModClass(ClassLoader.class));
        assertFalse(ModApiPolicy.isAllowedModClass(Runtime.class));
        assertFalse(ModApiPolicy.isAllowedModClass(Process.class));
        assertFalse(ModApiPolicy.isAllowedModClass(File.class));
        assertFalse(ModApiPolicy.isAllowedModClass(Path.class));
        assertFalse(ModApiPolicy.isAllowedModClass(Socket.class));
        assertFalse(ModApiPolicy.isAllowedModClass(URL.class));
        assertFalse(ModApiPolicy.isAllowedModClass(String.class));
        assertFalse(ModApiPolicy.isAllowedModClass(int.class));
        assertFalse(ModApiPolicy.isAllowedModClass(String[].class));

        // Explicit negative test proving real production dev.aurelia.* blocklist is active
        assertFalse(ModApiPolicy.isAllowedModClass(ModApiPolicy.class));
        assertFalse(ModApiPolicy.isAllowedModClass(ModApiApprovalStore.class));

        // Allowed mod package
        assertTrue(ModApiPolicy.isAllowedModClass(FakeReactorBlockEntity.class));
        assertTrue(ModApiPolicy.isAllowedModClass(FakeReactorController.class));
    }

    @Test
    void discoversOneHopOptionalControllerAndFiltersDangerousOrInheritedMethods() {
        FakeReactorController controller = new FakeReactorController();
        FakeReactorBlockEntity be = new FakeReactorBlockEntity(controller);

        List<ModApiPolicy.DiscoveredMethod> methods = ModApiPolicy.discoverOnObject("bigreactors", be, 64);
        assertFalse(methods.isEmpty());

        Map<String, ModApiPolicy.DiscoveredMethod> byDisplay = methods.stream()
                .collect(Collectors.toMap(ModApiPolicy.DiscoveredMethod::displayName, m -> m));

        // Hop 0 methods
        assertTrue(byDisplay.containsKey("getStatusText"));
        assertTrue(byDisplay.get("getStatusText").readOnly());
        assertFalse(byDisplay.get("getStatusText").cheatWarning());
        assertTrue(byDisplay.containsKey("setActiveDirect"));
        assertFalse(byDisplay.get("setActiveDirect").readOnly());
        assertFalse(byDisplay.get("setActiveDirect").cheatWarning());

        // Hop 1 Optional-unwrapped controller methods
        assertTrue(byDisplay.containsKey("getMultiblockController.isActive"));
        assertTrue(byDisplay.get("getMultiblockController.isActive").readOnly());
        assertTrue(byDisplay.containsKey("getMultiblockController.setActive"));
        assertFalse(byDisplay.get("getMultiblockController.setActive").readOnly());
        assertFalse(byDisplay.get("getMultiblockController.setActive").cheatWarning());

        assertTrue(byDisplay.containsKey("getMultiblockController.setAllControlRodInsertion"));
        assertFalse(byDisplay.get("getMultiblockController.setAllControlRodInsertion").cheatWarning());

        // Enum parameter metadata
        ModApiPolicy.DiscoveredMethod sideMode = byDisplay.get("getMultiblockController.setSideMode");
        assertNotNull(sideMode);
        assertEquals(List.of("enum:Side", "enum:Mode"), sideMode.paramTypes());
        assertEquals(List.of("NORTH", "SOUTH", "EAST", "WEST"), sideMode.enumValues().get("0"));
        assertEquals(List.of("INPUT", "OUTPUT", "DISABLED"), sideMode.enumValues().get("1"));

        // Cheat warning flags mutator, NOT read-only getter
        assertTrue(byDisplay.get("getMultiblockController.getEnergyStored").readOnly());
        assertFalse(byDisplay.get("getMultiblockController.getEnergyStored").cheatWarning());
        assertFalse(byDisplay.get("getMultiblockController.setEnergyStored").readOnly());
        assertTrue(byDisplay.get("getMultiblockController.setEnergyStored").cheatWarning());

        // Destructive getter name must not be marked read-only
        assertFalse(byDisplay.get("getMultiblockController.getAndClearBuffer").readOnly());

        // Deduplicated across FakeReactorController and IReactorControl
        long setActiveCount = methods.stream()
                .filter(m -> "getMultiblockController.setActive".equals(m.displayName()))
                .count();
        assertEquals(1, setActiveCount);

        // Dangerous & Object-inherited methods must be excluded
        assertFalse(byDisplay.containsKey("getClass"));
        assertFalse(byDisplay.containsKey("toString"));
        assertFalse(byDisplay.containsKey("hashCode"));
        assertFalse(byDisplay.containsKey("getMultiblockController.getClass"));
        assertFalse(byDisplay.containsKey("getMultiblockController.getDangerousLoader"));
        assertFalse(byDisplay.containsKey("getMultiblockController.getDangerousRuntime"));
        assertFalse(byDisplay.containsKey("getMultiblockController.acceptRawObject"));
        assertFalse(byDisplay.containsKey("getMultiblockController.acceptFile"));
    }

    @Test
    void returnsEmptyDiscoveryForEmptyOptionalAndBlockedRoot() {
        FakeReactorBlockEntity unformed = new FakeReactorBlockEntity(null);
        List<ModApiPolicy.DiscoveredMethod> methods = ModApiPolicy.discoverOnObject("bigreactors", unformed, 64);
        assertTrue(methods.stream().noneMatch(m -> m.hopPath().equals("getMultiblockController")));
        assertTrue(methods.stream().anyMatch(m -> m.methodName().equals("getStatusText")));

        // dev.aurelia.* root returns empty list immediately
        assertTrue(ModApiPolicy.discoverOnObject("aurelia", this, 64).isEmpty());
    }

    @Test
    void invokesHopOneMethodsWithValueAndEnumCoercion() {
        FakeReactorController controller = new FakeReactorController();
        FakeReactorBlockEntity be = new FakeReactorBlockEntity(controller);

        ModApiPolicy.InvokeResult r1 = ModApiPolicy.invokeOnObject(
                "bigreactors", be, "getMultiblockController", "setActive",
                List.of(), List.of(Boolean.TRUE), ModApiPolicy.ValueConverter.NOOP
        );
        assertTrue(r1.ok());
        assertFalse(r1.readOnly());
        assertTrue(r1.signature().startsWith("bigreactors|fake.bigreactors.FakeReactorController|getMultiblockController|setActive|boolean"));

        ModApiPolicy.InvokeResult r2 = ModApiPolicy.invokeOnObject(
                "bigreactors", be, "getMultiblockController", "setAllControlRodInsertion",
                List.of(), List.of(75.0), ModApiPolicy.ValueConverter.NOOP
        );
        assertTrue(r2.ok());
        assertEquals(75, controller.getControlRodInsertion());

        ModApiPolicy.InvokeResult r3 = ModApiPolicy.invokeOnObject(
                "bigreactors", be, "getMultiblockController", "setSideMode",
                List.of(), List.of("north", "output"), ModApiPolicy.ValueConverter.NOOP
        );
        assertTrue(r3.ok());

        ModApiPolicy.InvokeResult r4 = ModApiPolicy.invokeOnObject(
                "bigreactors", be, "getMultiblockController", "getSideSummary",
                List.of(), List.of(), ModApiPolicy.ValueConverter.NOOP
        );
        assertTrue(r4.ok());
        assertTrue(r4.readOnly());
        assertEquals("NORTH:OUTPUT", r4.returnValue());

        ModApiPolicy.InvokeResult status = ModApiPolicy.invokeOnObject(
                "bigreactors", be, "", "getStatusText",
                List.of(), List.of(), ModApiPolicy.ValueConverter.NOOP
        );
        assertTrue(status.ok());
        assertEquals("ONLINE", status.returnValue());

        // Attempting to invoke Object.getClass or dev.aurelia.* must fail
        ModApiPolicy.InvokeResult blockedMethod = ModApiPolicy.invokeOnObject(
                "bigreactors", be, "", "getClass",
                List.of(), List.of(), ModApiPolicy.ValueConverter.NOOP
        );
        assertFalse(blockedMethod.ok());

        ModApiPolicy.InvokeResult blockedRoot = ModApiPolicy.invokeOnObject(
                "aurelia", this, "", "hashCode",
                List.of(), List.of(), ModApiPolicy.ValueConverter.NOOP
        );
        assertFalse(blockedRoot.ok());
    }
}
