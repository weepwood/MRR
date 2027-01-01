package com.weepwood.imgapi.storage;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Drive callbacks directly so the close/completion order does not depend on a real HTTP connection.
class TimedHttpBodyTest {
    private final RecordingSubscription source = new RecordingSubscription();

    @Test
    void completionDrainsTheLastBuffersBeforeStableEndOfStream() throws IOException {
        try (var body = subscribe(Duration.ofSeconds(1))) {
            body.onNext(List.of(ByteBuffer.wrap(new byte[]{1, 2}), ByteBuffer.allocate(0),
                    ByteBuffer.wrap(new byte[]{(byte) 0xff})));
            body.onComplete();

            assertThat(body.readNBytes(2)).containsExactly(1, 2);
            assertThat(body.read()).isEqualTo(255);
            assertThat(source.requests).isOne();
            assertThat(body.read()).isEqualTo(-1);
            assertThat(body.read()).isEqualTo(-1);
        }
        assertThat(source.cancellations).isOne();
    }

    @Test
    void completionAfterCloseDoesNotTurnCancellationIntoEof() {
        var body = subscribe(Duration.ofSeconds(1));
        body.close();
        assertClosedAfterLateCompletion(body);
    }

    @Test
    void closingMidBufferDiscardsUnreadBytesAndLateDelivery() throws IOException {
        var body = subscribe(Duration.ofSeconds(1));
        body.onNext(List.of(ByteBuffer.wrap(new byte[]{7, 8})));
        assertThat(body.read()).isEqualTo(7);

        body.close();
        body.onNext(List.of(ByteBuffer.wrap(new byte[]{9})));
        assertClosedAfterLateCompletion(body);
    }

    @Test
    void failedReadPreservesTheUpstreamCauseAndCancelsDemand() {
        var body = subscribe(Duration.ofSeconds(1));
        var failure = new IOException("synthetic upstream error");
        body.onError(failure);

        assertThatThrownBy(body::read).isInstanceOf(IOException.class).hasCause(failure);
        assertClosedAfterLateCompletion(body);
    }

    @Test
    void interruptedReadRestoresTheInterruptFlagAndCancelsDemand() {
        var body = subscribe(Duration.ofSeconds(1));
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(body::read).isInstanceOf(IOException.class).hasCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertClosedAfterLateCompletion(body);
    }

    @Test
    void timeoutCancelsDemandBeforeAnyDataArrives() {
        var body = subscribe(Duration.ofNanos(1));
        assertThatThrownBy(body::read).isInstanceOf(SocketTimeoutException.class);
        assertClosedAfterLateCompletion(body);
    }

    private TimedHttpBody subscribe(Duration timeout) {
        var body = (TimedHttpBody) TimedHttpBody.handler(timeout).apply(null);
        body.onSubscribe(source);
        assertThat(body.getBody().toCompletableFuture().getNow(null)).isSameAs(body);
        assertThat(source.requests).isOne();
        return body;
    }

    private void assertClosedAfterLateCompletion(TimedHttpBody body) {
        assertThat(source.cancellations).isOne();
        body.onComplete();
        assertThatThrownBy(body::read).isInstanceOf(IOException.class).hasMessageContaining("closed");
        body.close();
        assertThat(source.cancellations).isOne();
        assertThat(source.requests).isOne();
    }

    private static final class RecordingSubscription implements Flow.Subscription {
        int requests;
        int cancellations;

        @Override
        public void request(long n) {
            assertThat(n).isOne();
            requests++;
        }

        @Override
        public void cancel() {
            cancellations++;
        }
    }
}
