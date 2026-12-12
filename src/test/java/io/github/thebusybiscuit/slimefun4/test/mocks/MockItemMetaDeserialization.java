package io.github.thebusybiscuit.slimefun4.test.mocks;

import java.util.Map;

import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.bukkit.configuration.serialization.SerializableAs;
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
            return shim;
        }
    }
}
