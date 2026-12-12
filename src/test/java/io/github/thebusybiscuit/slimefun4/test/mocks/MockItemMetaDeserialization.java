package io.github.thebusybiscuit.slimefun4.test.mocks;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.bukkit.configuration.serialization.SerializableAs;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;

import be.seeseemelk.mockbukkit.inventory.meta.ItemMetaMock;

/**
 * MockBukkit 3.133.2 cannot deserialize an {@link ItemMetaMock}, because {@code setVersion(int)} is
 * unimplemented. This shim registers a subclass under the mock's alias so that items round-trip through YAML.
 */
public final class MockItemMetaDeserialization {

    private static final String ALIAS = ItemMetaMock.class.getName();
    private static final String STACK_ALIAS = "be.seeseemelk.mockbukkit.inventory.ItemStackMock";

    private MockItemMetaDeserialization() {}

    public static void register() {
        ConfigurationSerialization.registerClass(Shim.class, ALIAS);
        // Items taken out of a mock inventory are ItemStackMocks; a real server serializes them as plain ItemStacks
        ConfigurationSerialization.registerClass(ItemStack.class, STACK_ALIAS);
    }

    public static void unregister() {
        ConfigurationSerialization.unregisterClass(ALIAS);
        ConfigurationSerialization.unregisterClass(STACK_ALIAS);
    }

    // Keeps the mock's alias when a deserialized meta is serialized again
    @SerializableAs("be.seeseemelk.mockbukkit.inventory.meta.ItemMetaMock")
    public static class Shim extends ItemMetaMock {

        public Shim() {
            super();
        }

        @Override
        public void setVersion(int version) {
            // Not implemented by MockBukkit
        }

        public static Shim deserialize(Map<String, Object> args) {
            Shim shim = new Shim();
            shim.deserializeInternal(args);
            shim.restoreItemFlagSet(args.get("ItemFlags"));
            return shim;
        }

        /*
         * deserializeInternal stores the deserialized collection as is, but clone() (used when the item is
         * put into a mock inventory) needs an EnumSet: EnumSet.copyOf fails on any other empty collection.
         */
        private void restoreItemFlagSet(Object flags) {
            Set<ItemFlag> set = EnumSet.noneOf(ItemFlag.class);

            if (flags instanceof Collection<?> collection) {
                for (Object flag : collection) {
                    set.add(flag instanceof ItemFlag itemFlag ? itemFlag : ItemFlag.valueOf(String.valueOf(flag)));
                }
            }

            try {
                Field field = ItemMetaMock.class.getDeclaredField("hideFlags");
                field.setAccessible(true);
                field.set(this, set);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Could not restore the item flags of a deserialized ItemMetaMock", e);
            }
        }
    }
}
