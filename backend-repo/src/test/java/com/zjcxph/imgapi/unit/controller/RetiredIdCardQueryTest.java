package com.zjcxph.imgapi.unit.controller;

import com.zjcxph.imgapi.controller.SearchController;
import com.zjcxph.imgapi.service.SearchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RetiredIdCardQueryTest {

    @Test
    void retiredGetRoutesReturnHttpGoneWithoutQueryingPatients() throws Exception {
        SearchService service = mock(SearchService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchController(service)).build();

        for (String route : new String[] {
                "/api/v1/search/getBAHByEncryptID",
                "/api/v1/search/getBAHByEncryptIDLegacy",
                "/api/v1/search/getBAHByID/synthetic-id"
        }) {
            mvc.perform(get(route))
                    .andExpect(status().isGone())
                    .andExpect(header().string("Cache-Control", "private, no-store"))
                    .andExpect(jsonPath("$.code").value(410));
        }
        verifyNoInteractions(service);
    }

    @Test
    void authorizationStillSeparatesSearchFromPatientPermission() throws Exception {
        SearchService service = mock(SearchService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchController(service))
                .addInterceptors(new com.zjcxph.imgapi.interceptors.AuthorizationInterceptor()).build();
        var actor = new com.zjcxph.imgapi.common.AuthSession();
        actor.setRoleCode("OPERATOR");
        actor.setPermissions(java.util.List.of("record:read"));
        String path = "/api/v1/search/getBAHByID/synthetic-marker";
        String attr = com.zjcxph.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE;
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).requestAttr(attr, actor)).andExpect(status().isForbidden());
        actor.setPermissions(java.util.List.of("search:read"));
        mvc.perform(get(path).requestAttr(attr, actor)).andExpect(status().isGone());
        verifyNoInteractions(service);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/search/getBAHByID")
                .requestAttr(attr, actor).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"idCard\":\"000000000000000000\"}"))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(service).getBAHByID("000000000000000000");
    }

}
