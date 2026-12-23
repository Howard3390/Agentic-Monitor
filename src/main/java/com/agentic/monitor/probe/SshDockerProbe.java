package com.agentic.monitor.probe;

import com.agentic.monitor.inventory.AssetConfig;
import com.agentic.monitor.util.Sanitizer;
import com.agentic.monitor.util.Times;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.connection.channel.direct.Session;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * live 模式 Docker 探针：通过 SSHJ 执行三条固定只读命令，模型不接触命令字符串。
 * 主机密钥必须已在 ~/.ssh/known_hosts 中，未知或变更的密钥直接拒绝。
 */
public class SshDockerProbe implements DockerProbe {

    public static final String CMD_VERSION = "docker version --format '{{.Server.Version}}'";
    public static final String CMD_PS = "docker ps -a --format '{{json .}}'";
    public static final String CMD_STATS = "docker stats --no-stream --format '{{json .}}'";
    public static final List<String> FIXED_COMMANDS = List.of(CMD_VERSION, CMD_PS, CMD_STATS);

    public static final int CONNECT_TIMEOUT_MS = 8000;
    public static final int AUTH_TIMEOUT_MS = 8000;
    public static final long COMMAND_TIMEOUT_MS = 20_000L;
    public static final int OUTPUT_LIMIT_BYTES = 200_000;

    private final EnvProvider env;
    private final ObjectMapper objectMapper;
    private final Path knownHostsFile;

    public SshDockerProbe(EnvProvider env, ObjectMapper objectMapper) {
        this(env, objectMapper, KnownHostsKeyVerifier.defaultKnownHostsFile());
    }

    public SshDockerProbe(EnvProvider env, ObjectMapper objectMapper, Path knownHostsFile) {
        this.env = env;
        this.objectMapper = objectMapper;
        this.knownHostsFile = knownHostsFile;
    }

    @Override
    public Map<String, Object> probe(String asset, AssetConfig config) {
        LinkedHashMap<String, Object> base = new LinkedHashMap<>();
        base.put("asset", asset);
        base.put("kind", "docker");
        base.put("host", config.host());
        base.put("checked_at", Times.nowIso());
        try {
            ServiceConnection connection = ServiceConnection.resolve(asset, config, "docker", env);
            Map<String, Object> result = check(connection, knownHostsFile);
            base.putAll(result);
            base.put("ok", true);
        } catch (ProbeConfigException ex) {
            base.put("ok", false);
            base.put("error_code", ex.getErrorCode());
            base.put("error", ex.getMessage());
        } catch (HostKeyRejectedException ex) {
            base.put("ok", false);
            base.put("error_code", "host_key_rejected");
            base.put("error", "docker check failed: host key verification failed");
        } catch (DockerProbeException ex) {
            base.put("ok", false);
            base.put("error_code", ex.getErrorCode());
            base.put("error", ex.getMessage());
        } catch (RuntimeException ex) {
            if (ex.getCause() instanceof HostKeyRejectedException) {
                base.put("ok", false);
                base.put("error_code", "host_key_rejected");
                base.put("error", "docker check failed: host key verification failed");
            } else {
                base.put("ok", false);
                base.put("error_code", classifyFailure(ex));
                base.put("error", "docker check failed: " + Sanitizer.exceptionType(ex));
            }
        }
        return base;
    }

    private static String classifyFailure(RuntimeException ex) {
        String type = Sanitizer.exceptionType(ex);
        if (hasTimeout(ex)) {
            return "probe_timeout";
        }
        if (type.contains("Auth")) {
            return "auth_failed";
        }
        return "connection_failed";
    }

    private static boolean hasTimeout(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth++ < 8) {
            if (current.getClass().getSimpleName().contains("Timeout")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /** 执行固定的三条只读命令并整理结果；连接与会话在 finally 中释放。 */
    Map<String, Object> check(ServiceConnection connection, Path knownHostsPath) {
        SSHClient client = new SSHClient();
        try {
            client.addHostKeyVerifier(new KnownHostsKeyVerifier(List.of(knownHostsPath)));
            client.setConnectTimeout(CONNECT_TIMEOUT_MS);
            client.setTimeout(CONNECT_TIMEOUT_MS);
            try {
                client.connect(connection.host(), connection.port());
            } catch (HostKeyRejectedException ex) {
                throw ex;
            } catch (IOException ex) {
                if (ex.getCause() instanceof HostKeyRejectedException) {
                    throw new HostKeyRejectedException();
                }
                if (ex instanceof java.net.SocketTimeoutException || ex.getCause() instanceof java.net.SocketTimeoutException) {
                    throw new DockerProbeException("probe_timeout", "docker check failed: timeout");
                }
                throw new DockerProbeException("connection_failed",
                        "docker check failed: " + Sanitizer.exceptionType(ex));
            }
            try {
                client.authPassword(connection.user(), connection.password());
            } catch (IOException ex) {
                String type = Sanitizer.exceptionType(ex);
                if (type.contains("Auth")) {
                    throw new DockerProbeException("auth_failed", "docker check failed: authentication failed");
                }
                if (ex instanceof java.net.SocketTimeoutException) {
                    throw new DockerProbeException("probe_timeout", "docker check failed: timeout");
                }
                throw new DockerProbeException("auth_failed", "docker check failed: " + type);
            }
            String version = sshCommand(client, CMD_VERSION);
            List<Map<String, Object>> containers = jsonLines(sshCommand(client, CMD_PS));
            List<Map<String, Object>> stats = jsonLines(sshCommand(client, CMD_STATS));
            return DockerOutputParser.build(version, containers, stats);
        } catch (HostKeyRejectedException | DockerProbeException ex) {
            throw ex;
        } catch (IOException ex) {
            if (ex.getCause() instanceof HostKeyRejectedException) {
                throw new HostKeyRejectedException();
            }
            throw new DockerProbeException("connection_failed", "docker check failed: " + Sanitizer.exceptionType(ex));
        } finally {
            try {
                client.close();
            } catch (IOException ignored) {
                // 忽略关闭异常
            }
        }
    }

    /** 执行单条固定命令：命令超时 20 秒，stdout/stderr 各自最多 200000 字节。 */
    String sshCommand(SSHClient client, String command) {
        try (Session session = client.startSession(); Session.Command cmd = session.exec(command)) {
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            AtomicLong stdoutTotal = new AtomicLong();
            AtomicLong stderrTotal = new AtomicLong();
            AtomicReference<IOException> readError = new AtomicReference<>();
            Thread outReader = Thread.ofVirtual().name("docker-stdout").start(
                    () -> drain(cmd.getInputStream(), stdout, stdoutTotal, readError));
            Thread errReader = Thread.ofVirtual().name("docker-stderr").start(
                    () -> drain(cmd.getErrorStream(), stderr, stderrTotal, readError));
            boolean timedOut = false;
            try {
                cmd.join(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (net.schmizz.sshj.connection.ConnectionException ex) {
                // 连接关闭等情况由退出状态判断
            }
            Integer exitStatus = cmd.getExitStatus();
            if (exitStatus == null) {
                timedOut = true;
            } else {
                joinQuietly(outReader);
                joinQuietly(errReader);
            }
            if (timedOut) {
                try {
                    cmd.close();
                } catch (Exception ignored) {
                    // 忽略
                }
                throw new DockerProbeException("probe_timeout", "docker check failed: timeout");
            }
            if (stdoutTotal.get() > OUTPUT_LIMIT_BYTES || stderrTotal.get() > OUTPUT_LIMIT_BYTES) {
                throw new DockerProbeException("output_too_large", "Docker output exceeds 200 KB");
            }
            if (readError.get() != null) {
                throw new DockerProbeException("command_failed", "docker check failed: read error");
            }
            byte[] errorBytes = stderr.toByteArray();
            if (exitStatus != 0) {
                String errorText = new String(errorBytes, StandardCharsets.UTF_8);
                throw new DockerProbeException("command_failed",
                        "Docker command failed (exit " + exitStatus + "): "
                                + Sanitizer.truncate(errorText, 300));
            }
            return new String(stdout.toByteArray(), StandardCharsets.UTF_8).strip();
        } catch (DockerProbeException ex) {
            throw ex;
        } catch (IOException ex) {
            String type = Sanitizer.exceptionType(ex);
            if (type.contains("Timeout") || ex instanceof java.net.SocketTimeoutException) {
                throw new DockerProbeException("probe_timeout", "docker check failed: timeout");
            }
            throw new DockerProbeException("command_failed", "docker check failed: " + type);
        }
    }

    private static void drain(InputStream input, ByteArrayOutputStream buffer, AtomicLong total,
                              AtomicReference<IOException> error) {
        byte[] chunk = new byte[8192];
        try (input) {
            int read;
            while ((read = input.read(chunk)) != -1) {
                long before = total.get();
                long after = before + read;
                total.set(after);
                int room = (int) Math.max(0, OUTPUT_LIMIT_BYTES + 1 - before);
                if (room > 0) {
                    buffer.write(chunk, 0, Math.min(read, room));
                }
            }
        } catch (IOException ex) {
            error.compareAndSet(null, ex);
        }
    }

    private static void joinQuietly(Thread thread) {
        try {
            thread.join(5000L);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    List<Map<String, Object>> jsonLines(String value) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (value == null) {
            return rows;
        }
        for (String line : value.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                Map<String, Object> row = objectMapper.readValue(line,
                        new TypeReference<LinkedHashMap<String, Object>>() {
                        });
                rows.add(row);
            } catch (Exception ex) {
                throw new DockerProbeException("invalid_output", "docker check failed: invalid output");
            }
        }
        return rows;
    }
}