package com.agentic.monitor.units;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 容量展示工具：内部数值与展示分离，按十进制 MB/GB 显示，达到 1000 MB 改用 GB。
 * 行为与旧项目 units.py 保持一致：不修改原记录、不重复换算、不使用科学计数法。
 */
public final class CapacityFormatter {

    public static final double BYTES_PER_GIB = 1024d * 1024d * 1024d;

    private static final Map<String, Double> BINARY_UNITS = Map.of(
            "kib", 1024d,
            "mib", 1024d * 1024d,
            "gib", 1024d * 1024d * 1024d,
            "tib", 1024d * 1024d * 1024d * 1024d);

    private static final Pattern BINARY_SIZE = Pattern.compile(
            "(?<![A-Za-z0-9_.])(?<number>\\d[\\d,]*(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)"
                    + "\\s*(?<unit>TiB|GiB|MiB|KiB)(?![A-Za-z])",
            Pattern.CASE_INSENSITIVE);

    private CapacityFormatter() {
    }

    /** 字节数 → 十进制 MB/GB 文本；null 显示为 —。 */
    public static String formatBytes(Number value) {
        if (value == null) {
            return "—";
        }
        double bytes = value.doubleValue();
        if (Double.isNaN(bytes) || Double.isInfinite(bytes)) {
            return "—";
        }
        double megabytes = bytes / 1_000_000d;
        double roundedMegabytes = BigDecimal.valueOf(megabytes).setScale(2, RoundingMode.HALF_EVEN).doubleValue();
        double amount;
        String unit;
        if (roundedMegabytes >= 1000d) {
            amount = bytes / 1_000_000_000d;
            unit = "GB";
        } else {
            amount = megabytes;
            unit = "MB";
        }
        int decimals = amount >= 100 ? 1 : amount >= 1 ? 2 : 3;
        BigDecimal scaled = BigDecimal.valueOf(amount).setScale(decimals, RoundingMode.HALF_EVEN);
        DecimalFormat format = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.ROOT));
        format.setMinimumFractionDigits(decimals);
        format.setMaximumFractionDigits(decimals);
        format.setGroupingUsed(true);
        String label = format.format(scaled);
        if (label.contains(".")) {
            label = stripTrailingZeros(label);
        }
        return label + " " + unit;
    }

    private static String stripTrailingZeros(String label) {
        String trimmed = label;
        while (trimmed.endsWith("0")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith(".")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /** 旧记录中的 GiB 数值 → 十进制 MB/GB 文本。 */
    public static String formatGib(Number value) {
        if (value == null) {
            return "—";
        }
        return formatBytes(value.doubleValue() * BYTES_PER_GIB);
    }

    /** 把文本中的二进制容量（KiB/MiB/GiB/TiB，含科学计数法）转换成十进制 MB/GB。 */
    public static String formatCapacityText(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = BINARY_SIZE.matcher(text);
        StringBuilder builder = new StringBuilder();
        while (matcher.find()) {
            String numberText = matcher.group("number").replace(",", "");
            double number;
            try {
                number = Double.parseDouble(numberText);
            } catch (NumberFormatException ex) {
                matcher.appendReplacement(builder, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            double multiplier = BINARY_UNITS.get(matcher.group("unit").toLowerCase(Locale.ROOT));
            String replacement = formatBytes(number * multiplier);
            matcher.appendReplacement(builder, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    /**
     * 对外公开版本：把 *_gib 转成 *_size 文本，字符串中的二进制容量归一化。
     * 返回新对象，不修改原始记录（原始记录继续以内部数值保存）。
     */
    public static Object publicUnits(Object value) {
        if (value instanceof Map<?, ?> map) {
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                Object item = entry.getValue();
                if (key.endsWith("_gib")) {
                    String newKey = key.substring(0, key.length() - 4) + "_size";
                    result.put(newKey, publicGibValue(item));
                } else {
                    result.put(key, publicUnits(item));
                }
            }
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) {
                result.add(publicUnits(item));
            }
            return result;
        }
        if (value instanceof String text) {
            return formatCapacityText(text).replace("_gib", "_size").replace("GiB", "MB/GB");
        }
        return value;
    }

    private static Object publicGibValue(Object item) {
        if (item == null) {
            return "—";
        }
        if (item instanceof Number number) {
            return formatGib(number);
        }
        return publicUnits(item);
    }
}