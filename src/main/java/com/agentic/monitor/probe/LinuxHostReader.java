package com.agentic.monitor.probe;

import com.agentic.monitor.util.Sanitizer;
import com.agentic.monitor.util.Times;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通过 Net-SNMP 的固定 OID 巡检 Linux 主机（OID 集合与计算公式与旧项目 snmp_host.py 一致）。
 * 模型不能指定 OID；本类只读取固定指标并保留部分成功与 warnings。
 */
public class LinuxHostReader {

    public static final String BASE = "1.3.6.1.4.1.2021";
    public static final long KIB_PER_GIB = 1024L * 1024L;
    public static final double BYTES_PER_GIB = 1024d * 1024d * 1024d;
    public static final String CPU_IDLE = BASE + ".11.11.0";
    public static final String MEM_TOTAL = BASE + ".4.5.0";
    public static final String MEM_FREE = BASE + ".4.6.0";
    public static final String MEM_AVAILABLE = BASE + ".4.27.0";
    public static final String DISK_PATH = BASE + ".9.1.2";
    public static final String DISK_AVAIL = BASE + ".9.1.7";
    public static final String DISK_USED_PERCENT = BASE + ".9.1.9";
    public static final String DISK_INODE_PERCENT = BASE + ".9.1.10";
    public static final String HR_DESCR = "1.3.6.1.2.1.25.2.3.1.3";
    public static final String HR_UNITS = "1.3.6.1.2.1.25.2.3.1.4";
    public static final String HR_SIZE = "1.3.6.1.2.1.25.2.3.1.5";
    public static final String HR_USED = "1.3.6.1.2.1.25.2.3.1.6";
    public static final String IF_NAME = "1.3.6.1.2.1.31.1.1.1.1";
    public static final String IF_IN = "1.3.6.1.2.1.31.1.1.1.6";
    public static final String IF_OUT = "1.3.6.1.2.1.31.1.1.1.10";
    public static final String IF_STATUS = "1.3.6.1.2.1.2.2.1.8";

    public static final long DISK_WALK_LIMIT = 32;
    public static final long HR_WALK_LIMIT = 64;
    public static final long IF_WALK_LIMIT = 32;
    /** live 中两次网卡计数采样的等待时间约一秒。 */
    public static final long DEFAULT_SAMPLE_WINDOW_MS = 1000L;

    /** 时间源：sleep 与 nanoTime 成对注入，便于测试实际耗时计算。 */
    public interface TimeSource {
        long nanoTime();

        void sleep(long millis) throws InterruptedException;

        TimeSource SYSTEM = new TimeSource() {
            @Override
            public long nanoTime() {
                return System.nanoTime();
            }

            @Override
            public void sleep(long millis) throws InterruptedException {
                Thread.sleep(millis);
            }
        };
    }

    private final long sampleWindowMs;
    private final TimeSource timeSource;

    public LinuxHostReader() {
        this(DEFAULT_SAMPLE_WINDOW_MS, TimeSource.SYSTEM);
    }

    public LinuxHostReader(long sampleWindowMs, TimeSource timeSource) {
        this.sampleWindowMs = sampleWindowMs;
        this.timeSource = timeSource;
    }

    /**
     * 一次按需巡检：标量 + 分区/网卡发现 + 约一秒网卡速率采样。
     * 返回观测映射（包含 host/port/kind=linux_snmp/ok/connectivity/cpu/memory/disks/interfaces 等）。
     */
    public Map<String, Object> inspect(String host, int port, SnmpSession session, String community) {
        List<String> warnings = new ArrayList<>();
        LinkedHashMap<String, Object> connectivity = new LinkedHashMap<>();
        connectivity.put("snmp_reachable", false);
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("host", host);
        result.put("port", port);
        result.put("kind", "linux_snmp");
        result.put("ok", false);
        result.put("connectivity", connectivity);

        try {
            Map<String, String> basic = session.get(List.of(CPU_IDLE, MEM_TOTAL, MEM_FREE, MEM_AVAILABLE));
            connectivity.put("snmp_reachable", true);
            Long idle = number(basic.get(CPU_IDLE));
            Long total = number(basic.get(MEM_TOTAL));
            Long free = number(basic.get(MEM_FREE));
            Long available = number(basic.get(MEM_AVAILABLE));

            LinkedHashMap<String, Object> cpu = new LinkedHashMap<>();
            cpu.put("idle_percent", idle);
            cpu.put("utilization_percent", idle == null ? null : 100L - idle);
            cpu.put("window", "约过去一分钟");
            result.put("cpu", cpu);

            LinkedHashMap<String, Object> memory = new LinkedHashMap<>();
            memory.put("total_gib", total == null ? null : Times.round(total / (double) KIB_PER_GIB, 3));
            memory.put("free_gib", free == null ? null : Times.round(free / (double) KIB_PER_GIB, 3));
            memory.put("available_gib", available == null ? null : Times.round(available / (double) KIB_PER_GIB, 3));
            memory.put("free_percent",
                    (total != null && total != 0 && free != null) ? Times.round(free * 100.0 / total, 1) : null);
            memory.put("available_percent",
                    (total != null && total != 0 && available != null) ? Times.round(available * 100.0 / total, 1) : null);
            memory.put("note", "容量单位为 GiB；available_gib 估计可供新进程使用的内存，free_gib 仅为空闲内存");
            result.put("memory", memory);

            if (idle == null) {
                warnings.add("CPU 空闲率 OID 不可用");
            }
            if (total == null || free == null) {
                warnings.add("内存 OID 不可用");
            }
            if (available == null) {
                warnings.add("memSysAvail OID 不可用，无法报告可用内存");
            }

            List<LinkedHashMap<String, Object>> disks = new ArrayList<>();
            try {
                Map<Integer, String> diskRows = session.walk(DISK_PATH, (int) Math.min(Integer.MAX_VALUE, DISK_WALK_LIMIT));
                for (Map.Entry<Integer, String> row : diskRows.entrySet()) {
                    int idx = row.getKey();
                    List<String> oids = List.of(DISK_AVAIL + "." + idx, DISK_USED_PERCENT + "." + idx,
                            DISK_INODE_PERCENT + "." + idx);
                    Map<String, String> data = session.get(oids);
                    Long availableKb = number(data.get(oids.get(0)));
                    LinkedHashMap<String, Object> disk = new LinkedHashMap<>();
                    disk.put("path", row.getValue());
                    disk.put("index", idx);
                    disk.put("available_gib",
                            availableKb == null ? null : Times.round(availableKb / (double) KIB_PER_GIB, 3));
                    disk.put("used_percent", number(data.get(oids.get(1))));
                    disk.put("inode_used_percent", number(data.get(oids.get(2))));
                    disk.put("source", "dskTable");
                    disks.add(disk);
                }
                if (disks.isEmpty()) {
                    Map<Integer, String> hrRows = session.walk(HR_DESCR, (int) Math.min(Integer.MAX_VALUE, HR_WALK_LIMIT));
                    for (Map.Entry<Integer, String> row : hrRows.entrySet()) {
                        String path = row.getValue();
                        if (path == null || !path.startsWith("/")) {
                            continue;
                        }
                        int idx = row.getKey();
                        List<String> oids = List.of(HR_UNITS + "." + idx, HR_SIZE + "." + idx, HR_USED + "." + idx);
                        Map<String, String> data = session.get(oids);
                        Long units = number(data.get(oids.get(0)));
                        Long size = number(data.get(oids.get(1)));
                        Long used = number(data.get(oids.get(2)));
                        if (units == null || size == null || used == null || units <= 0 || size <= 0) {
                            continue;
                        }
                        LinkedHashMap<String, Object> disk = new LinkedHashMap<>();
                        disk.put("path", path);
                        disk.put("index", idx);
                        disk.put("available_gib",
                                Times.round(Math.max(size - used, 0) * (double) units / BYTES_PER_GIB, 3));
                        disk.put("used_percent", Times.round(used * 100.0 / size, 1));
                        disk.put("inode_used_percent", null);
                        disk.put("source", "hrStorage");
                        disks.add(disk);
                    }
                    if (!disks.isEmpty()) {
                        warnings.add("dskTable 未配置，分区来自 HOST-RESOURCES-MIB；inode 使用率不可用");
                    } else {
                        warnings.add("没有发现分区；可在 snmpd.conf 配置 disk / 或 includeAllDisks");
                    }
                }
            } catch (ProbeInterruptedException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                warnings.add("分区查询失败：" + safeMessage(ex, community));
            }
            result.put("disks", disks);

            List<LinkedHashMap<String, Object>> interfaces = new ArrayList<>();
            try {
                Map<Integer, String> allNames = session.walk(IF_NAME, (int) Math.min(Integer.MAX_VALUE, IF_WALK_LIMIT));
                Map<Integer, String> names = new LinkedHashMap<>();
                for (Map.Entry<Integer, String> row : allNames.entrySet()) {
                    if (row.getValue() != null && !"lo".equals(row.getValue())) {
                        names.put(row.getKey(), row.getValue());
                    }
                }
                for (Map.Entry<Integer, String> row : names.entrySet()) {
                    int idx = row.getKey();
                    List<String> oids = List.of(IF_STATUS + "." + idx, IF_IN + "." + idx, IF_OUT + "." + idx);
                    Map<String, String> data = session.get(oids);
                    Long status = number(data.get(oids.get(0)));
                    LinkedHashMap<String, Object> item = new LinkedHashMap<>();
                    item.put("name", row.getValue());
                    item.put("index", idx);
                    item.put("up", status != null && status == 1L);
                    item.put("rx_bytes_total", number(data.get(oids.get(1))));
                    item.put("tx_bytes_total", number(data.get(oids.get(2))));
                    interfaces.add(item);
                }
                if (!interfaces.isEmpty()) {
                    long start = timeSource.nanoTime();
                    try {
                        timeSource.sleep(sampleWindowMs);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new ProbeInterruptedException();
                    }
                    double elapsedSeconds = Math.max((timeSource.nanoTime() - start) / 1_000_000_000d, 0.001);
                    for (LinkedHashMap<String, Object> item : interfaces) {
                        int idx = (Integer) item.get("index");
                        List<String> oids = List.of(IF_IN + "." + idx, IF_OUT + "." + idx);
                        Map<String, String> data = session.get(oids);
                        Long previousRx = number(item.get("rx_bytes_total"));
                        Long currentRx = number(data.get(oids.get(0)));
                        Long previousTx = number(item.get("tx_bytes_total"));
                        Long currentTx = number(data.get(oids.get(1)));
                        item.put("rx_bytes_per_second", rate(currentRx, previousRx, elapsedSeconds));
                        item.put("tx_bytes_per_second", rate(currentTx, previousTx, elapsedSeconds));
                        item.put("rx_bytes_total", currentRx);
                        item.put("tx_bytes_total", currentTx);
                    }
                    boolean missingCounter = false;
                    for (LinkedHashMap<String, Object> item : interfaces) {
                        if (item.get("rx_bytes_total") == null || item.get("tx_bytes_total") == null) {
                            missingCounter = true;
                            break;
                        }
                    }
                    if (missingCounter) {
                        warnings.add("部分网卡不支持 64 位流量计数器");
                    }
                } else {
                    warnings.add("没有发现非 loopback 网卡");
                }
            } catch (ProbeInterruptedException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                warnings.add("网卡查询失败：" + safeMessage(ex, community));
            }
            result.put("interfaces", interfaces);

            boolean ok = idle != null || total != null || !disks.isEmpty() || !interfaces.isEmpty();
            result.put("ok", ok);
            if (!ok) {
                result.put("error", "SNMP 已响应，但所需监控 OID 都不可用");
                result.put("error_code", "no_metrics");
            }
            if (!warnings.isEmpty()) {
                result.put("warnings", warnings);
            }
        } catch (ProbeInterruptedException ex) {
            result.put("ok", false);
            result.put("error", "SNMP interrupted");
            result.put("error_code", "cancelled");
            Thread.currentThread().interrupt();
        } catch (RuntimeException ex) {
            result.put("ok", false);
            result.put("error", safeMessage(ex, community));
            result.put("error_code", ex instanceof SnmpException snmp ? snmp.getErrorCode() : "snmp_error");
        } finally {
            result.put("checked_at", Times.iso(Instant.now()));
        }
        return result;
    }

    private static Double rate(Long current, Long previous, double elapsedSeconds) {
        if (current == null || previous == null || current < previous) {
            return null;
        }
        return Times.round((current - previous) / elapsedSeconds, 1);
    }

    private static String safeMessage(RuntimeException ex, String community) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            message = ex.getClass().getSimpleName();
        }
        return Sanitizer.redact(message, community);
    }

    static Long number(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}