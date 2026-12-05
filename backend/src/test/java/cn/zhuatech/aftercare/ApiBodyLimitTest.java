package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

/** 传输层边界保护不改写支付/接入签名正文。知华科技 https://www.zhuatech.cn/ */
class ApiBodyLimitTest {
    @Test
    void preservesOriginalUtf8BytesWhitespaceAndContentLength() throws Exception {
        byte[] raw =
                " { \"source\" : \"中文来源\", \"items\" : [] } \n".getBytes(StandardCharsets.UTF_8);
        var request = new MockHttpServletRequest("POST", "/api/integrations/query/records");
        request.setContentType("application/json");
        request.setContent(raw);
        var response = new MockHttpServletResponse();
        var wrapped = ApiBodyLimit.bounded(request, response);
        assertNotNull(wrapped);
        assertEquals(raw.length, wrapped.getContentLengthLong());
        assertArrayEquals(raw, wrapped.getInputStream().readAllBytes());
        assertTrue(wrapped.getInputStream().isFinished());
    }

    @Test
    void exactLimitAllowedAndOneMoreByteRejectedWithoutPartialBody() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/login");
        request.setContent(new byte[ApiBodyLimit.MAX_BYTES]);
        assertNotNull(ApiBodyLimit.bounded(request, new MockHttpServletResponse()));
        request.setContent(new byte[ApiBodyLimit.MAX_BYTES + 1]);
        var response = new MockHttpServletResponse();
        assertNull(ApiBodyLimit.bounded(request, response));
        assertEquals(413, response.getStatus());
        assertTrue(response.getContentAsString().contains("1 MiB"));
    }

    @Test
    void unknownLengthStillBoundedAndMultipartCannotBypassJsonEndpoint() throws Exception {
        var request =
                new MockHttpServletRequest("POST", "/api/inbound") {
                    @Override
                    public int getContentLength() {
                        return -1;
                    }

                    @Override
                    public long getContentLengthLong() {
                        return -1;
                    }
                };
        request.setContentType("multipart/form-data; boundary=fake");
        request.setContent(new byte[ApiBodyLimit.MAX_BYTES + 3]);
        var response = new MockHttpServletResponse();
        assertNull(ApiBodyLimit.bounded(request, response));
        assertEquals(413, response.getStatus());
    }

    @Test
    void onlyActualAttachmentEndpointUsesMultipartLimit() throws Exception {
        var upload = new MockHttpServletRequest("POST", "/api/attachments/12345678-abcd");
        upload.setContentType("multipart/form-data; boundary=valid");
        upload.setContent(new byte[2 * 1024 * 1024]);
        assertSame(upload, ApiBodyLimit.bounded(upload, new MockHttpServletResponse()));
        upload.setContent(new byte[5 * 1024 * 1024 + 1]);
        var response = new MockHttpServletResponse();
        assertNull(ApiBodyLimit.bounded(upload, response));
        assertEquals(413, response.getStatus());
        var read = new MockHttpServletRequest("GET", "/api/me");
        assertSame(read, ApiBodyLimit.bounded(read, new MockHttpServletResponse()));
    }

    @Test
    void receiptUploadUsesServletMultipartButReviewKeepsJsonLimit() throws Exception {
        var upload=new MockHttpServletRequest("POST","/api/entities/bills/B-1/channel-receipts");
        upload.setContentType("multipart/form-data; boundary=test");
        upload.setContent(new byte[2*1024*1024]);
        assertSame(upload,ApiBodyLimit.bounded(upload,new MockHttpServletResponse()));
        var review=new MockHttpServletRequest("POST","/api/entities/bills/B-1/channel-receipts/R-1/review");
        review.setContentType(upload.getContentType());review.setContent(upload.getContentAsByteArray());
        var response=new MockHttpServletResponse();
        assertNull(ApiBodyLimit.bounded(review,response));assertEquals(413,response.getStatus());
    }
}
