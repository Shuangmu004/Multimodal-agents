package com.lin.aiagent.support.streaming;

import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.FluxSink;

import java.util.List;

/**
 * 将阻塞式 Agent 逻辑中的事件推送到 WebFlux {@link org.springframework.http.codec.ServerSentEvent} 流。
 * 可在任意线程调用 {@link #emit(String, String)}，底层 {@link FluxSink} 为线程安全。
 */
public final class AgentSseBridge {

    private final FluxSink<ServerSentEvent<String>> sink;
    /** 非空时记录 thinking / thinking_content 的 data，供落库「深度思考」 */
    private final List<String> thinkingCapture;
    private volatile boolean completed;

    public AgentSseBridge(FluxSink<ServerSentEvent<String>> sink) {
        this(sink, null);
    }

    public AgentSseBridge(FluxSink<ServerSentEvent<String>> sink, List<String> thinkingCapture) {
        this.sink = sink;
        this.thinkingCapture = thinkingCapture;
    }

    private void captureIfThinking(String eventName, String data) {
        if (thinkingCapture == null || data == null || data.isBlank()) {
            return;
        }
        if ("thinking".equals(eventName) || "thinking_content".equals(eventName)) {
            thinkingCapture.add(data);
        }
    }

    public void emit(String eventName, String data) {
        if (completed || data == null) {
            return;
        }
        captureIfThinking(eventName, data);
        try {
            ServerSentEvent.Builder<String> b = ServerSentEvent.builder(data);
            if (eventName != null && !eventName.isBlank()) {
                b.event(eventName);
            }
            sink.next(b.build());
        } catch (Exception ignored) {
            // 订阅已取消或 sink 已终止
        }
    }

    public void emitData(String data) {
        emit(null, data);
    }

    /** 将子流原样并入当前 SSE（用于 LinManus 外层先握手、内层 super.runStream 转发）。 */
    public void forward(ServerSentEvent<String> sse) {
        if (completed || sse == null) {
            return;
        }
        String ev = sse.event() != null ? sse.event() : "";
        if (thinkingCapture != null && ("thinking".equals(ev) || "thinking_content".equals(ev))) {
            String d = sse.data() != null ? sse.data() : "";
            if (!d.isBlank()) {
                thinkingCapture.add(d);
            }
        }
        try {
            sink.next(sse);
        } catch (Exception ignored) {
        }
    }

    public void complete() {
        if (completed) {
            return;
        }
        completed = true;
        try {
            sink.complete();
        } catch (Exception ignored) {
        }
    }

    public void completeWithError(Throwable t) {
        if (completed) {
            return;
        }
        completed = true;
        try {
            if (t == null) {
                sink.complete();
            } else {
                sink.error(t);
            }
        } catch (Exception ignored) {
        }
    }

    public boolean isCompleted() {
        return completed;
    }
}
