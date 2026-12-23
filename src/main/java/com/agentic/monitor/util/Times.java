package com.agentic.monitor.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** UTC 时间与数值舍入工具，避免各模块各自实现导致口径不一致。 */
public final class Times {

    private Times() {
    }

    /** ISO-8601 UTC，精确到秒，例如 2026-12-23T06:31:12Z。 */
    public static String iso(Instant instant) {
        return instant.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** 当前时间（截断到秒），观测 checked_at 统一使用该口径。 */
    public static Instant nowSeconds() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS);
    }

    /** 当前 UTC 时间字符串（截断到秒）。 */
    public static String nowIso() {
        return iso(nowSeconds());
    }

    public static String isoOrNull(Instant instant) {
        return instant == null ? null : iso(instant);
    }

    /** 与 Python round(x, digits) 接近的十进制舍入（银行家舍入）。 */
    public static double round(double value, int digits) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return value;
        }
        return BigDecimal.valueOf(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }
}