package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.OssCapabilityProbe;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OssCapabilityControllerTest {
    @Test void rejectsUnauthenticatedReadAndRemotePlainHttpWriteBeforeNetwork(){
        var probe=mock(OssCapabilityProbe.class);
        var controller=new OssCapabilityController(probe,mock(MedicalAccess.class),mock(PlatformTransactionManager.class));
        var request=new MockHttpServletRequest();request.setRemoteAddr("192.0.2.3");request.addHeader("X-Forwarded-Proto","https");
        assertThatThrownBy(()->controller.settings(new MockHttpServletResponse())).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(()->controller.run(new OssCapabilityController.ProbeRequest("write",true),request,new MockHttpServletResponse())).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(()->controller.run(new OssCapabilityController.ProbeRequest("other",true),request,new MockHttpServletResponse())).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(probe);
    }
}
