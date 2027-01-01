package com.weepwood.imgapi.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.assertj.core.api.Assertions.assertThat;

class BackendRestartGateTest {
    @Test
    void admittedWritesBlockRestartAndRestartBlocksNewWrites() throws Exception {
        var gate = new BackendRestartGate();
        var write = new MockHttpServletRequest("POST", "/api/v1/scan/write");
        gate.doFilter(write, new MockHttpServletResponse(), (request, response) -> assertThat(gate.begin()).isFalse());
        assertThat(gate.begin()).isTrue();
        assertThat(gate.begin()).isFalse();
        var blocked = new MockHttpServletResponse();
        gate.doFilter(new MockHttpServletRequest("POST", "/api/v1/scan/write"), blocked,
                (request, response) -> { throw new AssertionError("write admitted during restart"); });
        assertThat(blocked.getStatus()).isEqualTo(503);
        gate.doFilter(new MockHttpServletRequest("GET", BackendRestartGate.PATH), new MockHttpServletResponse(),
                (request, response) -> assertThat(gate.isRestarting()).isTrue());
        gate.abort();
        assertThat(gate.begin()).isTrue();
    }
}
