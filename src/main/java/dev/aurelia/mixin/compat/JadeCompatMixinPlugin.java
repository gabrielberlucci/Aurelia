package dev.aurelia.mixin.compat;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Enables the optional Jade compatibility mixin only when Jade is present on the classpath.
 * Keeping this config separate from {@code aurelia.mixins.json} guarantees vanilla clients and
 * dedicated servers without Jade never attempt to resolve {@code snownee.jade.*} targets.
 */
public final class JadeCompatMixinPlugin implements IMixinConfigPlugin {

    private boolean jadePresent;

    @Override
    public void onLoad(String mixinPackage) {
        // Probe the resource instead of Class.forName: loading the target class during mixin
        // config preparation would make Mixin reject it as "loaded too early".
        jadePresent = hasJadeResource();
    }

    private static boolean hasJadeResource() {
        String path = "snownee/jade/overlay/RayTracing.class";
        try {
            ClassLoader cl = JadeCompatMixinPlugin.class.getClassLoader();
            if (cl != null && cl.getResource(path) != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            ClassLoader ctx = Thread.currentThread().getContextClassLoader();
            return ctx != null && ctx.getResource(path) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (jadePresent) {
            return true;
        }
        // Defensive fallback: when this mixin is actually being applied, Jade's target class is
        // already loading, so ModList is initialized and authoritative.
        try {
            Class<?> modListClass = Class.forName("net.neoforged.fml.ModList");
            Object modList = modListClass.getMethod("get").invoke(null);
            Object loaded = modListClass.getMethod("isLoaded", String.class).invoke(modList, "jade");
            return Boolean.TRUE.equals(loaded);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
