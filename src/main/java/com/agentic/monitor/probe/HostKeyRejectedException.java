package com.agentic.monitor.probe;

/** SSH 主机密钥未知、变更或被吊销时抛出；拒绝建立连接。 */
public class HostKeyRejectedException extends RuntimeException {

    public HostKeyRejectedException() {
        super("host key verification failed");
    }
}