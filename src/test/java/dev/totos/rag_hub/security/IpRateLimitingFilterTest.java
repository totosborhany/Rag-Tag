package dev.totos.rag_hub.security;

import dev.totos.rag_hub.exception.ApiException;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.distributed.proxy.RemoteBucketBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("IpRateLimitingFilter & RateLimitHandler - Bucket4j Per-IP Rate Limiting (Req 24)")
class IpRateLimitingFilterTest {

    @Mock private ProxyManager<String> proxyManager;
    @Mock private RemoteBucketBuilder<String> bucketBuilder;
    @Mock private BucketProxy bucketProxy;
    @Mock private RateLimitHandler rateLimitHandler;
    @Mock private HandlerExceptionResolver exceptionResolver;

    private IpRateLimitingFilter filter;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;
    private MockFilterChain chain;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        lenient().when(proxyManager.builder()).thenReturn(bucketBuilder);
        lenient().when(bucketBuilder.build(anyString(), any(Supplier.class))).thenReturn(bucketProxy);

        filter = new IpRateLimitingFilter(proxyManager, rateLimitHandler);
        request = new MockHttpServletRequest("GET", "/api/v1/conversations");
        request.setRemoteAddr("203.0.113.42");
        response = new MockHttpServletResponse();
        chain = new MockFilterChain();
    }

    @Test
    @DisplayName("allowed request sets X-Rate-Limit-Remaining header and continues filter chain")
    @SuppressWarnings("unchecked")
    void allowedRequest_setsRemainingHeaderAndContinuesChain() throws Exception {
        when(bucketProxy.tryConsumeAndReturnRemaining(1)).thenReturn(ConsumptionProbe.consumed(9, 0));

        filter.doFilter(request, response, chain);

        verify(bucketBuilder).build(eq("rate_limit:ip:203.0.113.42"), any(Supplier.class));
        assertThat(response.getHeader("X-Rate-Limit-Remaining")).isEqualTo("9");
        assertThat(chain.getRequest()).isSameAs(request);
        verifyNoInteractions(rateLimitHandler);
    }

    @Test
    @DisplayName("10th request (0 remaining tokens) is still allowed with X-Rate-Limit-Remaining: 0")
    void tenthRequest_zeroRemaining_stillAllowed() throws Exception {
        when(bucketProxy.tryConsumeAndReturnRemaining(1)).thenReturn(ConsumptionProbe.consumed(0, 0));

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader("X-Rate-Limit-Remaining")).isEqualTo("0");
        assertThat(chain.getRequest()).isSameAs(request);
        verifyNoInteractions(rateLimitHandler);
    }

    @Test
    @DisplayName("11th request (rejected probe) blocks chain and delegates retry seconds to RateLimitHandler")
    void rejectedRequest_blocksChainAndCallsHandler() throws Exception {
        when(bucketProxy.tryConsumeAndReturnRemaining(1))
                .thenReturn(ConsumptionProbe.rejected(0, 42_000_000_000L, 42_000_000_000L));

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getHeader("X-Rate-Limit-Remaining")).isNull();
        verify(rateLimitHandler).handleRateLimitExceeded(request, response, 42L);
    }

    @Test
    @DisplayName("RateLimitHandler sets X-Rate-Limit-Retry-After-Seconds header and resolves 429 ApiException")
    void rateLimitHandler_setsHeaderAndResolves429() {
        RateLimitHandler realHandler = new RateLimitHandler(exceptionResolver);

        realHandler.handleRateLimitExceeded(request, response, 35L);

        assertThat(response.getHeader("X-Rate-Limit-Retry-After-Seconds")).isEqualTo("35");

        ArgumentCaptor<Exception> exCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(exceptionResolver).resolveException(eq(request), eq(response), isNull(), exCaptor.capture());
        assertThat(exCaptor.getValue()).isInstanceOfSatisfying(ApiException.class, apiEx -> {
            assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(apiEx.getMessage()).contains("35 seconds");
        });
    }
}
