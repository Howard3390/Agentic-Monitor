package com.agentic.monitor.units;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CapacityFormatterTest {

    @Test
    void capacityUsesMbThenGbWithoutScientificNotation() {
        assertEquals("0.033 MB", CapacityFormatter.formatBytes(32768));
        assertEquals("1 MB", CapacityFormatter.formatBytes(1_000_000));
        assertEquals("1 GB", CapacityFormatter.formatBytes(1_000_000_000));
        assertEquals("0.033 MB", CapacityFormatter.formatGib(0.000031));
        assertEquals("约 0.033 MB", CapacityFormatter.formatCapacityText("约 3.1e-05 GiB"));
        assertEquals("4.29 GB", CapacityFormatter.formatGib(4.0));
        assertEquals("—", CapacityFormatter.formatBytes(null));
        assertEquals("—", CapacityFormatter.formatGib(null));
    }

    @Test
    void thousandMegabytesSwitchesToGb() {
        assertTrue(CapacityFormatter.formatBytes(999_000_000).endsWith(" MB"));
        assertEquals("999 MB", CapacityFormatter.formatBytes(999_000_000));
        assertEquals("1 GB", CapacityFormatter.formatBytes(1_000_000_000));
        assertEquals("123.5 GB", CapacityFormatter.formatBytes(123_456_789_000L));
        assertEquals("123.4 MB", CapacityFormatter.formatBytes(123_400_000));
        assertEquals("536.9 MB", CapacityFormatter.formatGib(0.5));
    }

    @Test
    void binaryCapacityTextIsNormalized() {
        assertEquals("约 2.15 GB", CapacityFormatter.formatCapacityText("约 2 GiB"));
        assertEquals("1.07 GB", CapacityFormatter.formatCapacityText("1024 MiB"));
        assertEquals("无容量文本", CapacityFormatter.formatCapacityText("无容量文本"));
        assertEquals("1.05 MB", CapacityFormatter.formatCapacityText("1,024 KiB"));
    }

    @Test
    void historyConversionKeepsOriginalValuesUntouched() {
        LinkedHashMap<String, Object> nestedItem = new LinkedHashMap<>();
        nestedItem.put("memory_used_gib", null);
        List<Object> nested = new ArrayList<>();
        nested.add(nestedItem);
        LinkedHashMap<String, Object> observation = new LinkedHashMap<>();
        observation.put("total_gib", 0.000031);
        observation.put("nested", nested);

        @SuppressWarnings("unchecked")
        Map<String, Object> converted = (Map<String, Object>) CapacityFormatter.publicUnits(observation);

        assertEquals("0.033 MB", converted.get("total_size"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> convertedNested = (List<Map<String, Object>>) converted.get("nested");
        assertEquals("—", convertedNested.get(0).get("memory_used_size"));
        assertFalse(converted.containsKey("total_gib"));
        // 原记录保持不变（仍为内部数值）
        assertTrue(observation.containsKey("total_gib"));
        assertEquals(0.000031, observation.get("total_gib"));
        assertEquals(null, nestedItem.get("memory_used_gib"));
        assertFalse(nestedItem.containsKey("memory_used_size"));
    }

    @Test
    void publicUnitsConvertsStringsAndUnderscoreKeys() {
        @SuppressWarnings("unchecked")
        Map<String, Object> converted = (Map<String, Object>) CapacityFormatter.publicUnits(Map.of(
                "note", "容量单位为 GiB；available_gib 估计可用内存"));
        assertEquals("容量单位为 MB/GB；available_size 估计可用内存", converted.get("note"));
        @SuppressWarnings("unchecked")
        Map<String, Object> zero = (Map<String, Object>) CapacityFormatter.publicUnits(Map.of("x_gib", 0L));
        assertEquals("0 MB", zero.get("x_size"));
    }
}