package com.agentic.monitor.demo;

import com.agentic.monitor.probe.LinuxHostReader;

import java.util.LinkedHashMap;
import java.util.Map;

/** demo 固定夹具：全部为脱敏的模拟数据，不连接任何真实主机。 */
public final class DemoFixtures {

    public static final String ASSET_LINUX = "example-linux";
    public static final String ASSET_FALLBACK = "example-fallback";
    public static final String ASSET_SLOW = "example-slow";

    private DemoFixtures() {
    }

    public static FixtureSnmpSession snmpSession(String asset) {
        if (ASSET_FALLBACK.equals(asset)) {
            return fallbackSession();
        }
        if (ASSET_SLOW.equals(asset)) {
            return slowSession();
        }
        return linuxSession();
    }

    /** 正常 dskTable 场景：CPU 空闲率 99%（使用率 1%），4 GiB 内存。 */
    private static FixtureSnmpSession linuxSession() {
        FixtureSnmpSession session = new FixtureSnmpSession()
                .scalar(LinuxHostReader.CPU_IDLE, 99)
                .scalar(LinuxHostReader.MEM_TOTAL, 4L * 1024 * 1024)
                .scalar(LinuxHostReader.MEM_FREE, 1L * 1024 * 1024)
                .scalar(LinuxHostReader.MEM_AVAILABLE, 2L * 1024 * 1024)
                .walk(LinuxHostReader.DISK_PATH, rows(3, "/", 4, "/var/lib/docker"))
                .scalar(LinuxHostReader.DISK_AVAIL + ".3", 2L * 1024 * 1024)
                .scalar(LinuxHostReader.DISK_USED_PERCENT + ".3", 50)
                .scalar(LinuxHostReader.DISK_INODE_PERCENT + ".3", 10)
                .scalar(LinuxHostReader.DISK_AVAIL + ".4", 13_107_200L)
                .scalar(LinuxHostReader.DISK_USED_PERCENT + ".4", 61)
                .scalar(LinuxHostReader.DISK_INODE_PERCENT + ".4", 4)
                .walk(LinuxHostReader.IF_NAME, rows(1, "lo", 2, "eth0", 3, "eth1"))
                .scalar(LinuxHostReader.IF_STATUS + ".1", 1)
                .scalar(LinuxHostReader.IF_STATUS + ".2", 1)
                .scalar(LinuxHostReader.IF_STATUS + ".3", 1)
                .counter(LinuxHostReader.IF_IN + ".1", 1_000L, 0L)
                .counter(LinuxHostReader.IF_OUT + ".1", 2_000L, 0L)
                .counter(LinuxHostReader.IF_IN + ".2", 10_000_000L, 12_500L)
                .counter(LinuxHostReader.IF_OUT + ".2", 5_000_000L, 6_400L)
                .counter(LinuxHostReader.IF_IN + ".3", 20_000_000L, 3_200L)
                .counter(LinuxHostReader.IF_OUT + ".3", 8_000_000L, 1_600L);
        return session;
    }

    /** 分区回退场景：dskTable 为空，hrStorage 提供挂载点，inode 使用率不可用。 */
    private static FixtureSnmpSession fallbackSession() {
        FixtureSnmpSession session = new FixtureSnmpSession()
                .scalar(LinuxHostReader.CPU_IDLE, 95)
                .scalar(LinuxHostReader.MEM_TOTAL, 8L * 1024 * 1024)
                .scalar(LinuxHostReader.MEM_FREE, 512L * 1024)
                .scalar(LinuxHostReader.MEM_AVAILABLE, 3L * 1024 * 1024)
                .walk(LinuxHostReader.HR_DESCR, rows(
                        11, "Available memory",
                        34, "/",
                        35, "/var/log",
                        36, "/tmp",
                        37, "/boot"))
                .scalar(LinuxHostReader.HR_UNITS + ".34", 4096)
                .scalar(LinuxHostReader.HR_SIZE + ".34", 262_144)
                .scalar(LinuxHostReader.HR_USED + ".34", 65_536)
                .scalar(LinuxHostReader.HR_UNITS + ".35", 4096)
                .scalar(LinuxHostReader.HR_SIZE + ".35", 1_048_576)
                .scalar(LinuxHostReader.HR_USED + ".35", 786_432)
                .scalar(LinuxHostReader.HR_UNITS + ".36", 1024)
                .scalar(LinuxHostReader.HR_SIZE + ".36", 524_288)
                .scalar(LinuxHostReader.HR_USED + ".36", 262_144)
                .scalar(LinuxHostReader.HR_UNITS + ".37", 1024)
                .scalar(LinuxHostReader.HR_SIZE + ".37", 524_288)
                .scalar(LinuxHostReader.HR_USED + ".37", 524_288)
                .walk(LinuxHostReader.IF_NAME, rows(1, "lo", 2, "eth0"))
                .scalar(LinuxHostReader.IF_STATUS + ".1", 1)
                .scalar(LinuxHostReader.IF_STATUS + ".2", 1)
                .counter(LinuxHostReader.IF_IN + ".1", 1_000L, 0L)
                .counter(LinuxHostReader.IF_OUT + ".1", 2_000L, 0L)
                .counter(LinuxHostReader.IF_IN + ".2", 50_000_000L, 12_500L)
                .counter(LinuxHostReader.IF_OUT + ".2", 20_000_000L, 6_400L);
        return session;
    }

    /** 慢速场景：数值正常，但由 DemoSnmpProbe 注入慢速延迟，便于演示取消。 */
    private static FixtureSnmpSession slowSession() {
        return new FixtureSnmpSession()
                .scalar(LinuxHostReader.CPU_IDLE, 90)
                .scalar(LinuxHostReader.MEM_TOTAL, 4L * 1024 * 1024)
                .scalar(LinuxHostReader.MEM_FREE, 2L * 1024 * 1024)
                .scalar(LinuxHostReader.MEM_AVAILABLE, 3L * 1024 * 1024)
                .walk(LinuxHostReader.DISK_PATH, rows(3, "/"))
                .scalar(LinuxHostReader.DISK_AVAIL + ".3", 5_242_880L)
                .scalar(LinuxHostReader.DISK_USED_PERCENT + ".3", 72)
                .scalar(LinuxHostReader.DISK_INODE_PERCENT + ".3", 15)
                .walk(LinuxHostReader.IF_NAME, rows(1, "lo", 2, "eth0"))
                .scalar(LinuxHostReader.IF_STATUS + ".1", 1)
                .scalar(LinuxHostReader.IF_STATUS + ".2", 1)
                .counter(LinuxHostReader.IF_IN + ".1", 1_000L, 0L)
                .counter(LinuxHostReader.IF_OUT + ".1", 2_000L, 0L)
                .counter(LinuxHostReader.IF_IN + ".2", 60_000_000L, 12_500L)
                .counter(LinuxHostReader.IF_OUT + ".2", 30_000_000L, 6_400L);
    }

    private static Map<Integer, String> rows(Object... pairs) {
        LinkedHashMap<Integer, String> rows = new LinkedHashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            rows.put((Integer) pairs[index], String.valueOf(pairs[index + 1]));
        }
        return rows;
    }

    public static Map<String, Object> dockerPsRow(String name, String image, String state, String status) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("Names", name);
        row.put("Image", image);
        row.put("State", state);
        row.put("Status", status);
        return row;
    }

    public static Map<String, Object> dockerStatsRow(String name, String cpu, String memUsage, String memPerc,
                                                     String pids) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("Name", name);
        row.put("CPUPerc", cpu);
        row.put("MemUsage", memUsage);
        row.put("MemPerc", memPerc);
        row.put("PIDs", pids);
        return row;
    }
}