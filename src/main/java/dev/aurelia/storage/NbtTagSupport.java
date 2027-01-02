package dev.aurelia.storage;

import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Converts Minecraft {@link Tag} trees into bounded plain-Java maps/lists/scalars using the hard
 * caps from {@link BlockInspectionSupport}. Shared by block-entity NBT inspection and item
 * data-component inspection so payloads stay small and JSON-safe.
 */
public final class NbtTagSupport {

    private NbtTagSupport() {
    }

    /**
     * Converts {@code tag} to plain Java and sanitizes it under {@link BlockInspectionSupport.SanitizeLimits#DEFAULT}.
     */
    public static BlockInspectionSupport.SanitizedResult bounded(@Nullable Tag tag) {
        AtomicBoolean preTruncated = new AtomicBoolean(false);
        Object plain = tagToPlainJava(
                tag,
                0,
                BlockInspectionSupport.MAX_NBT_DEPTH,
                BlockInspectionSupport.MAX_NBT_LIST_ITEMS,
                BlockInspectionSupport.MAX_NBT_COMPOUND_KEYS,
                preTruncated
        );
        BlockInspectionSupport.SanitizedResult sanitized = BlockInspectionSupport.sanitizeNbtTree(
                plain, BlockInspectionSupport.SanitizeLimits.DEFAULT
        );
        if (preTruncated.get() && !sanitized.truncated()) {
            return new BlockInspectionSupport.SanitizedResult(
                    sanitized.value(), true, sanitized.estimatedBytes()
            );
        }
        return sanitized;
    }

    /**
     * Recursively converts an NBT tag into plain Java values, stopping at the configured limits.
     */
    public static Object tagToPlainJava(
            @Nullable Tag tag,
            int depth,
            int maxDepth,
            int maxListItems,
            int maxCompoundKeys,
            AtomicBoolean truncated
    ) {
        if (tag == null) {
            return null;
        }
        if (tag instanceof NumericTag numeric) {
            return numeric.getAsNumber();
        }
        if (tag instanceof StringTag str) {
            return str.getAsString();
        }
        if (tag instanceof CompoundTag compound) {
            if (depth >= maxDepth) {
                truncated.set(true);
                return "{depth_limit}";
            }
            Map<String, Object> out = new LinkedHashMap<>();
            int count = 0;
            for (String key : compound.getAllKeys()) {
                if (count >= maxCompoundKeys) {
                    truncated.set(true);
                    break;
                }
                out.put(key, tagToPlainJava(compound.get(key), depth + 1, maxDepth, maxListItems, maxCompoundKeys, truncated));
                count++;
            }
            return out;
        }
        if (tag instanceof ListTag listTag) {
            if (depth >= maxDepth) {
                truncated.set(true);
                return "[depth_limit]";
            }
            int limit = Math.min(listTag.size(), maxListItems);
            if (listTag.size() > maxListItems) {
                truncated.set(true);
            }
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(tagToPlainJava(listTag.get(i), depth + 1, maxDepth, maxListItems, maxCompoundKeys, truncated));
            }
            return out;
        }
        if (tag instanceof ByteArrayTag byteArray) {
            byte[] arr = byteArray.getAsByteArray();
            if (arr.length > maxListItems) {
                truncated.set(true);
            }
            int limit = Math.min(arr.length, maxListItems);
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(arr[i]);
            }
            return out;
        }
        if (tag instanceof IntArrayTag intArray) {
            int[] arr = intArray.getAsIntArray();
            if (arr.length > maxListItems) {
                truncated.set(true);
            }
            int limit = Math.min(arr.length, maxListItems);
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(arr[i]);
            }
            return out;
        }
        if (tag instanceof LongArrayTag longArray) {
            long[] arr = longArray.getAsLongArray();
            if (arr.length > maxListItems) {
                truncated.set(true);
            }
            int limit = Math.min(arr.length, maxListItems);
            List<Object> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                out.add(arr[i]);
            }
            return out;
        }
        return tag.getAsString();
    }
}
