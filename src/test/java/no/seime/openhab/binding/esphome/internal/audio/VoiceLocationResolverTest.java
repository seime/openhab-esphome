package no.seime.openhab.binding.esphome.internal.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.semantics.ManagedSemanticTagProvider;
import org.openhab.core.semantics.internal.SemanticTagRegistryImpl;
import org.openhab.core.semantics.model.DefaultSemanticTagProvider;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.link.ItemChannelLinkRegistry;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VoiceLocationResolverTest {

    private static final ChannelUID CHANNEL = new ChannelUID("esphome:device:satellite:voiceAssistant");

    @Mock
    private ItemRegistry itemRegistry;
    @Mock
    private ItemChannelLinkRegistry itemChannelLinkRegistry;
    @Mock
    private ManagedSemanticTagProvider managedSemanticTagProvider;

    private final Map<String, Item> items = new HashMap<>();
    private VoiceLocationResolver resolver;

    @BeforeEach
    void setUp() {
        when(managedSemanticTagProvider.getAll()).thenReturn(List.of());
        // registers openHAB's default semantic tags
        new SemanticTagRegistryImpl(new DefaultSemanticTagProvider(), managedSemanticTagProvider);
        when(itemRegistry.get(anyString())).thenAnswer(invocation -> items.get(invocation.getArgument(0)));
        when(itemChannelLinkRegistry.getLinkedItemNames(CHANNEL)).thenReturn(Set.of());
        resolver = new VoiceLocationResolver(itemRegistry, itemChannelLinkRegistry);
    }

    @Test
    void findsTheLocationOfTheLinkedItem() {
        group("Kitchen", "Kitchen");
        link(item("Satellite_State", "Kitchen"));

        assertEquals("Kitchen", resolver.resolve(CHANNEL));
    }

    @Test
    void findsTheLocationThroughAnEquipment() {
        group("Kitchen", "Kitchen");
        group("Satellite", "Speaker", "Kitchen");
        link(item("Satellite_State", "Satellite"));

        assertEquals("Kitchen", resolver.resolve(CHANNEL));
    }

    @Test
    void returnsNullWithoutALinkedItem() {
        group("Kitchen", "Kitchen");

        assertNull(resolver.resolve(CHANNEL));
    }

    @Test
    void returnsNullWhenTheLinkedItemIsNotInALocation() {
        group("Satellites", null);
        link(item("Satellite_State", "Satellites"));

        assertNull(resolver.resolve(CHANNEL));
    }

    @Test
    void usesTheFirstItemByNameWhenItemsAreInSeveralLocations() {
        group("Kitchen", "Kitchen");
        group("Office", "Office");
        link(item("B_State", "Office"), item("A_State", "Kitchen"));

        assertEquals("Kitchen", resolver.resolve(CHANNEL));
    }

    @Test
    void walksTheGroupsLikeOpenHABWhenTwoPathsReachTheSameGroup() {
        group("Kitchen", "Kitchen");
        group("Office", "Office");
        group("B", null, "Kitchen");
        group("C", null, "B");
        group("D", null, "Office");
        group("A", null, "C", "D");
        link(item("Satellite_State", "A", "B"));

        // openHAB looks through A, C and B before D
        assertEquals("Kitchen", resolver.resolve(CHANNEL));
    }

    @Test
    void stopsAtGroupsThatContainEachOther() {
        group("A", null, "B");
        group("B", null, "A");
        link(item("Satellite_State", "A"));

        assertNull(resolver.resolve(CHANNEL));
    }

    private void group(String name, @Nullable String tag, String... groupNames) {
        GroupItem group = new GroupItem(name);
        if (tag != null) {
            group.addTag(tag);
        }
        add(group, groupNames);
    }

    private String item(String name, String... groupNames) {
        add(new StringItem(name), groupNames);
        return name;
    }

    private void add(GenericItem item, String... groupNames) {
        item.addGroupNames(groupNames);
        items.put(item.getName(), item);
    }

    private void link(String... itemNames) {
        when(itemChannelLinkRegistry.getLinkedItemNames(CHANNEL)).thenReturn(Set.of(itemNames));
    }
}
