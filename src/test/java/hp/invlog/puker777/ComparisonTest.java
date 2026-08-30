package hp.invlog.puker777;

import org.junit.jupiter.api.Test;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;

public class ComparisonTest {

    private final Logger logger = Logger.getLogger("ComparisonTest");

    @Test
    public void testExtractSlotValid() {
        Map<String, Object> map = new HashMap<>();
        map.put("slot", 5);
        assertEquals(5, InventorySerializer.extractSlot(map, 10, 35, logger));

        map.clear();
        map.put("Slot", 12.0);
        assertEquals(12, InventorySerializer.extractSlot(map, 10, 35, logger));

        map.clear();
        map.put("index", "15");
        assertEquals(15, InventorySerializer.extractSlot(map, 10, 35, logger));

        map.clear();
        map.put("slot_id", 3);
        assertEquals(3, InventorySerializer.extractSlot(map, 10, 35, logger));
    }

    @Test
    public void testExtractSlotPriority() {
        Map<String, Object> map = new HashMap<>();
        map.put("index", 15);
        map.put("slot", 5);
        assertEquals(5, InventorySerializer.extractSlot(map, 10, 35, logger));

        map.clear();
        map.put("slot_id", 2);
        map.put("index", 8);
        assertEquals(8, InventorySerializer.extractSlot(map, 10, 35, logger));
    }

    @Test
    public void testExtractSlotNullAndInvalid() {
        Map<String, Object> map = new HashMap<>();
        map.put("slot", null);
        map.put("index", 8);
        assertEquals(8, InventorySerializer.extractSlot(map, 10, 35, logger));

        map.clear();
        map.put("slot", "abc");
        assertEquals(10, InventorySerializer.extractSlot(map, 10, 35, logger));

        map.clear();
        map.put("slot", true);
        assertEquals(10, InventorySerializer.extractSlot(map, 10, 35, logger));
    }

    @Test
    public void testExtractSlotOutOfBounds() {
        Map<String, Object> map = new HashMap<>();
        map.put("slot", 999);
        assertEquals(10, InventorySerializer.extractSlot(map, 10, 35, logger));

        map.clear();
        map.put("slot", -1);
        assertEquals(10, InventorySerializer.extractSlot(map, 10, 35, logger));
    }

    @Test
    public void testToRoman() {
        assertEquals("0", InventoryHistoryGUI.toRoman(0));
        assertEquals("-5", InventoryHistoryGUI.toRoman(-5));
        assertEquals("I", InventoryHistoryGUI.toRoman(1));
        assertEquals("III", InventoryHistoryGUI.toRoman(3));
        assertEquals("IV", InventoryHistoryGUI.toRoman(4));
        assertEquals("V", InventoryHistoryGUI.toRoman(5));
        assertEquals("IX", InventoryHistoryGUI.toRoman(9));
        assertEquals("X", InventoryHistoryGUI.toRoman(10));
        assertEquals("XXXIX", InventoryHistoryGUI.toRoman(39));
    }
}
