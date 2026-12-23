package com.agentic.monitor.probe;

/** 探针线程被取消或中断时抛出，用于尽快停止后续请求。 */
public class ProbeInterruptedException extends RuntimeException {

    public ProbeInterruptedException() {
        super("interrupted");
    }
}