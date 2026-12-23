package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.domain.page.PagedResult;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.store.application.command.store.CloseStoreCmd;
import com.dotran.oms.store.application.usecase.collection.AddProductCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.CreateStoreCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.GetCollectionProductsUseCase;
import com.dotran.oms.store.application.usecase.collection.GetListStoreCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.GetStoreCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.RemoveProductFromCollectionUseCase;
import com.dotran.oms.store.application.usecase.impex.CreateImportUploadUseCase;
import com.dotran.oms.store.application.usecase.impex.ImportStoreProductUseCase;
import com.dotran.oms.store.application.usecase.store.AddStoreAvailabilityUseCase;
import com.dotran.oms.store.application.usecase.store.CancelStoreAvailabilityUseCase;
import com.dotran.oms.store.application.usecase.store.CloseStoreUseCase;
import com.dotran.oms.store.application.usecase.store.CreateStoreUseCase;
import com.dotran.oms.store.application.usecase.store.GetStoreUseCase;
import com.dotran.oms.store.application.usecase.store.ReopenStoreUseCase;
import com.dotran.oms.store.application.usecase.storeconfig.SettingStoreBusinessHourUseCase;
import com.dotran.oms.store.application.usecase.storeconfig.SettingStoreConfigUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.CreateStoreProductUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.GetStoreProductDetailUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.SearchProductUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.UpdateStoreProductUseCase;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.infrastructure.rest.mapper.StoreCollectionRestMapper;
import com.dotran.oms.store.infrastructure.rest.mapper.StoreProductRestMapper;
import com.dotran.oms.store.infrastructure.rest.mapper.StoreRestMapper;
import com.dotran.oms.store.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The store, catalog and collection paths behind the committed security settings: which need a token and which three the
 * storefront reads without one. Who may use them is {@code SellerAccessGuardTest}; the whole application with a database
 * is {@code SellerAccessIT}.
 */
@WebMvcTest(controllers = {StoreController.class, StoreConfigController.class, StoreCollectionController.class,
        StoreProductController.class},
        properties = {
                "local.management.port=9048", "local.server.port=8048",
                "oms.security.issuer-uri=http://idp.test/realms/oms",
                "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
        })
@Import({SecurityConfig.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("Seller endpoints: security slice")
class SellerSecuritySliceTest {

    private static final String STORE = "/v1/store/merchants/00000000-0000-0000-0000-00000000a001"
            + "/stores/00000000-0000-0000-0000-00000000b001";
    private static final String ID = "00000000-0000-0000-0000-00000000c001";
    private static final String SUB = "kc-7f3a1c2e";

    @Autowired private MockMvc mvc;
    @MockBean private StoreRestMapper storeRestMapper;
    @MockBean private StoreCollectionRestMapper collectionRestMapper;
    @MockBean private StoreProductRestMapper productRestMapper;
    @MockBean private CreateStoreUseCase createStore;
    @MockBean private GetStoreUseCase getStore;
    @MockBean private CloseStoreUseCase closeStore;
    @MockBean private ReopenStoreUseCase reopenStore;
    @MockBean private AddStoreAvailabilityUseCase addAvailability;
    @MockBean private CancelStoreAvailabilityUseCase cancelAvailability;
    @MockBean private SettingStoreBusinessHourUseCase businessHours;
    @MockBean private SettingStoreConfigUseCase storeConfig;
    @MockBean private CreateStoreCollectionUseCase createCollection;
    @MockBean private GetStoreCollectionUseCase getCollection;
    @MockBean private GetListStoreCollectionUseCase listCollections;
    @MockBean private AddProductCollectionUseCase addProducts;
    @MockBean private RemoveProductFromCollectionUseCase removeProducts;
    @MockBean private GetCollectionProductsUseCase collectionProducts;
    @MockBean private CreateStoreProductUseCase createProduct;
    @MockBean private UpdateStoreProductUseCase updateProduct;
    @MockBean private GetStoreProductDetailUseCase getProduct;
    @MockBean private SearchProductUseCase searchProducts;
    @MockBean private ImportStoreProductUseCase importProducts;
    @MockBean private CreateImportUploadUseCase createUpload;

    /** The body is invalid on purpose: the answer is 401, not a 400 that would describe the request. */
    @ParameterizedTest
    @ValueSource(strings = {
            "POST /v1/store/merchants/00000000-0000-0000-0000-00000000a001/stores",
            "PUT {s}/close", "PUT {s}/reopen", "PUT {s}/configs", "PUT {s}/business-hours",
            "POST {s}/availability", "POST {s}/availability/{id}/cancel",
            "GET {s}/collections", "POST {s}/collections", "GET {s}/collections/{id}",
            "GET {s}/collections/{id}/products", "POST {s}/collections/{id}/add-products",
            "POST {s}/collections/{id}/remove-products",
            "POST {s}/products", "PUT {s}/products/{id}", "POST {s}/products/import", "POST {s}/products/import-uploads",
            "HEAD {s}/collections", "HEAD {s}/collections/{id}",
            // the storefront's paths are open for GET only
            "HEAD {s}", "HEAD {s}/products/{id}", "DELETE {s}", "POST {s}/products/search"
    })
    @DisplayName("without a token: 401, also with an invalid body; no use case is called")
    void needsToken(String endpoint) throws Exception {
        String[] parts = endpoint.replace("{s}", STORE).replace("{id}", ID).split(" ");
        mvc.perform(request(HttpMethod.valueOf(parts[0]), parts[1]).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"));
        verifyNoInteractions(createStore, closeStore, reopenStore, addAvailability, cancelAvailability, businessHours,
                storeConfig, createCollection, getCollection, listCollections, addProducts, removeProducts,
                collectionProducts, createProduct, updateProduct, importProducts, createUpload, getStore, getProduct,
                searchProducts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/products/search", "/products/" + ID})
    @DisplayName("the storefront's three reads: 200 without a token")
    void storefrontReads(String path) throws Exception {
        when(searchProducts.search(any(), any())).thenReturn(PagedResult.<com.dotran.oms.store.application.dto
                .StoreProductReviewDto>builder().content(List.of()).build());
        mvc.perform(request(HttpMethod.GET, STORE + path)).andExpect(status().isOk());
    }

    /** The port of the socket the request arrived on, which no header can change. */
    private static RequestPostProcessor localPort(int port) {
        return request -> {
            request.setLocalPort(port);
            return request;
        };
    }

    @Test
    @DisplayName("actuator: main port 401, also with a spoofed Host …:9048; management port: only health and metrics pass")
    void actuator() throws Exception {
        for (String path : List.of("/actuator/health", "/actuator/metrics")) {
            mvc.perform(get(path).with(localPort(8048))).andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(localPort(8048)).header("Host", "stores.internal:9048"))
                    .andExpect(status().isUnauthorized());
            // passed the chain; this slice has no actuator endpoint
            mvc.perform(get(path).with(localPort(9048))).andExpect(status().isNotFound());
        }
        for (String path : List.of("/actuator", "/actuator/env", "/actuator/heapdump", "/nope")) {
            mvc.perform(get(path).with(localPort(9048))).andExpect(status().isUnauthorized());
        }
    }

    @Test
    @DisplayName("with a token the use case gets the token's user; its 403 and MEMBER_BUSY reach the client with their codes")
    void refusals() throws Exception {
        var user = jwt().jwt(j -> j.subject(SUB).audience(List.of("oms-api")).claim("azp", "oms-gateway"));
        when(storeRestMapper.fromRequestToCloseStoreCmd(any(UUID.class), any(UUID.class)))
                .thenAnswer(i -> new CloseStoreCmd());
        when(closeStore.close(any())).thenThrow(new ForbiddenException())
                .thenThrow(new MemberBusyException(new RuntimeException("x")));

        mvc.perform(put(STORE + "/close").with(user)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(put(STORE + "/close").with(user)).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("MEMBER_BUSY"));
        verify(closeStore, org.mockito.Mockito.times(2)).close(argThat(cmd -> UserId.of(SUB).equals(cmd.getActor())));
    }
}
