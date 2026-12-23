package com.agentic.monitor.probe;

import net.schmizz.sshj.transport.verification.HostKeyVerifier;
import net.schmizz.sshj.transport.verification.OpenSSHKnownHosts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;

/**
 * 严格的主机密钥校验：只接受 ~/.ssh/known_hosts 中已存在且未变更/未吊销的密钥，
 * 未知或变更的密钥直接拒绝（抛出 HostKeyRejectedException）。
 */
public final class KnownHostsKeyVerifier implements HostKeyVerifier {

    private final List<OpenSSHKnownHosts> sources;

    public KnownHostsKeyVerifier(List<Path> knownHostsFiles) throws IOException {
        List<OpenSSHKnownHosts> loaded = new ArrayList<>();
        if (knownHostsFiles != null) {
            for (Path file : knownHostsFiles) {
                if (file != null && Files.isRegularFile(file)) {
                    loaded.add(new OpenSSHKnownHosts(file.toFile()));
                }
            }
        }
        this.sources = List.copyOf(loaded);
    }

    public static Path defaultKnownHostsFile() {
        return Paths.get(System.getProperty("user.home", ""), ".ssh", "known_hosts");
    }

    public static KnownHostsKeyVerifier fromDefaultLocations() throws IOException {
        return new KnownHostsKeyVerifier(List.of(defaultKnownHostsFile()));
    }

    @Override
    public boolean verify(String hostname, int port, PublicKey key) {
        for (OpenSSHKnownHosts source : sources) {
            if (source.isRevoked(hostname, port, key)) {
                throw new HostKeyRejectedException();
            }
            if (source.verify(hostname, port, key)) {
                return true;
            }
        }
        throw new HostKeyRejectedException();
    }

    @Override
    public List<String> findExistingAlgorithms(String hostname, int port) {
        List<String> algorithms = new ArrayList<>();
        for (OpenSSHKnownHosts source : sources) {
            List<String> existing = source.findExistingAlgorithms(hostname, port);
            if (existing != null) {
                algorithms.addAll(existing);
            }
        }
        return algorithms;
    }

    @Override
    public boolean isRevoked(String hostname, int port, PublicKey key) {
        for (OpenSSHKnownHosts source : sources) {
            if (source.isRevoked(hostname, port, key)) {
                return true;
            }
        }
        return false;
    }
}