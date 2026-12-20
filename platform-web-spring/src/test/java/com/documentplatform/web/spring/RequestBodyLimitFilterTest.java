package com.documentplatform.web.spring;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.web.RequestTooLargeException;
import com.documentplatform.web.WebCode;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RequestBodyLimitFilterTest {

    static final List<String> DEFAULT_TYPES = List.of("multipart/*", "application/pdf");

    static MockHttpServletRequest post(String type, int size, boolean announced) {
        MockHttpServletRequest request = announced ? new MockHttpServletRequest("POST", "/api/items")
                : new MockHttpServletRequest("POST", "/api/items") {
                    @Override
                    public long getContentLengthLong() {
                        return -1;
                    }

                    @Override
                    public int getContentLength() {
                        return -1;
                    }
                };
        request.setContentType(type);
        request.setContent(new byte[size]);
        return request;
    }

    /** The chain reads the whole body, as a JSON endpoint would, and keeps what the read threw. */
    static final class ReadingChain extends MockFilterChain {
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        boolean called;
        final boolean reader;

        ReadingChain(boolean reader) {
            this.reader = reader;
        }

        @Override
        public void doFilter(ServletRequest request, jakarta.servlet.ServletResponse response) {
            called = true;
            try {
                if (reader) {
                    while (request.getReader().read() >= 0) { }
                } else {
                    byte[] buffer = new byte[100];
                    while (request.getInputStream().read(buffer, 0, buffer.length) >= 0) { }
                }
            } catch (IOException e) {
                thrown.set(e);
            }
        }
    }

    @Test
    void anAnnouncedBodyOverTheLimitGoesToTheAppsResolverAndIsNotRead() throws Exception {
        List<Exception> resolved = new ArrayList<>();
        HandlerExceptionResolver resolver = (request, response, handler, ex) -> {
            resolved.add(ex);
            response.setStatus(413);
            return new ModelAndView();
        };
        MockHttpServletResponse response = new MockHttpServletResponse();
        ReadingChain chain = new ReadingChain(false);
        new RequestBodyLimitFilter(1000, 1000L * 100, DEFAULT_TYPES, resolver).doFilter(post("application/json", 1001, true), response, chain);
        assertFalse(chain.called);
        assertEquals(1, resolved.size());
        assertEquals(WebCode.WEB_REQUEST_TOO_LARGE, HasPlatformCode.codeOf(resolved.get(0)).orElseThrow());
        assertEquals(1000, ((RequestTooLargeException) resolved.get(0)).limit());
        assertEquals(413, response.getStatus());
    }

    @Test
    void withNoResolverOrOneThatDoesNotHandleItTheAnswerIsABare413() throws Exception {
        for (HandlerExceptionResolver resolver : new HandlerExceptionResolver[]{null, (q, r, h, e) -> null}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            ReadingChain chain = new ReadingChain(false);
            new RequestBodyLimitFilter(1000, 1000L * 100, DEFAULT_TYPES, resolver).doFilter(post("application/json", 5000, true), response, chain);
            assertFalse(chain.called);
            assertEquals(413, response.getStatus());
        }
    }

    @Test
    void aBodyWithNoAnnouncedLengthIsStoppedOnceItPassesTheLimit() throws Exception {
        for (boolean reader : new boolean[]{false, true}) {
            ReadingChain chain = new ReadingChain(reader);
            new RequestBodyLimitFilter(1000, 1000L * 100, DEFAULT_TYPES, null)
                    .doFilter(post("application/json", 1001, false), new MockHttpServletResponse(), chain);
            assertTrue(chain.called);
            assertInstanceOf(RequestTooLargeException.class, chain.thrown.get(), "reader " + reader);
        }
    }

    @Test
    void aBodyUpToTheLimitIsReadInFull() throws Exception {
        for (boolean announced : new boolean[]{true, false}) {
            ReadingChain chain = new ReadingChain(false);
            new RequestBodyLimitFilter(1000, 1000L * 100, DEFAULT_TYPES, null)
                    .doFilter(post("application/json", 1000, announced), new MockHttpServletResponse(), chain);
            assertTrue(chain.called);
            assertNull(chain.thrown.get());
        }
    }

    @Test
    void aFileTypeHasTheFileLimitAndLooksAlikeDoNot() throws Exception {
        for (String file : new String[]{"multipart/form-data; boundary=x", "Application/PDF ; q=1", "MULTIPART/mixed"}) {
            ReadingChain chain = new ReadingChain(false);
            new RequestBodyLimitFilter(10, 10L * 100, DEFAULT_TYPES, null).doFilter(post(file, 1000, true), new MockHttpServletResponse(), chain);
            assertTrue(chain.called, file);
            assertNull(chain.thrown.get(), file);
        }
        for (String notAFile : new String[]{"application/pdfx", "application/json", "text/plain"}) {
            ReadingChain chain = new ReadingChain(false);
            MockHttpServletResponse response = new MockHttpServletResponse();
            new RequestBodyLimitFilter(10, 10L * 100, DEFAULT_TYPES, null).doFilter(post(notAFile, 5000, true), response, chain);
            assertFalse(chain.called, notAFile);
            assertEquals(413, response.getStatus(), notAFile);
        }
    }

    /** A's look on #121: the caller chooses the content type, so a file type is limited too, announced or not. */
    @Test
    void aBodyCalledAFileIsNeverUnlimited() throws Exception {
        RequestBodyLimitFilter filter = new RequestBodyLimitFilter(10, 1000, DEFAULT_TYPES, null);
        MockHttpServletResponse announced = new MockHttpServletResponse();
        ReadingChain notRead = new ReadingChain(false);
        filter.doFilter(post("application/pdf", 1001, true), announced, notRead);
        assertFalse(notRead.called);
        assertEquals(413, announced.getStatus());
        ReadingChain unannounced = new ReadingChain(false);
        filter.doFilter(post("application/pdf", 1001, false), new MockHttpServletResponse(), unannounced);
        RequestTooLargeException thrown = assertInstanceOf(RequestTooLargeException.class, unannounced.thrown.get());
        assertEquals(1000, thrown.limit());
        assertThrows(IllegalArgumentException.class, () -> new RequestBodyLimitFilter(10, 9, DEFAULT_TYPES, null));
    }

    @Test
    void theFileTypesAreTheInstallationsList() throws Exception {
        RequestBodyLimitFilter filter = new RequestBodyLimitFilter(10, 10L * 100, List.of("image/*"), null);
        ReadingChain image = new ReadingChain(false);
        filter.doFilter(post("image/png", 900, true), new MockHttpServletResponse(), image);
        assertTrue(image.called);
        MockHttpServletResponse pdf = new MockHttpServletResponse();
        filter.doFilter(post("application/pdf", 5000, true), pdf, new ReadingChain(false));
        assertEquals(413, pdf.getStatus(), "the default list is replaced, not added to");
    }

    @Test
    void theRequestHandedOnIsTheLimitedOne() throws Exception {
        AtomicReference<ServletRequest> seen = new AtomicReference<>();
        MockHttpServletRequest original = post("application/json", 10, true);
        new RequestBodyLimitFilter(1000, 1000L * 100, DEFAULT_TYPES, null).doFilter(original, new MockHttpServletResponse(),
                new MockFilterChain() {
                    @Override
                    public void doFilter(ServletRequest request, jakarta.servlet.ServletResponse response) {
                        seen.set(request);
                    }
                });
        assertNotSame(original, seen.get());
        assertEquals("/api/items", ((HttpServletRequest) seen.get()).getRequestURI());
        assertThrows(IllegalArgumentException.class, () -> new RequestBodyLimitFilter(0, 0L * 100, DEFAULT_TYPES, null));
    }
}
