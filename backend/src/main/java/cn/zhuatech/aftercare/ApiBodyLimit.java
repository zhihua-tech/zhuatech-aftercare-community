package cn.zhuatech.aftercare;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * JSON等普通API正文在解析前按字节限长，避免仅在业务方法中校验已经分配的大字符串。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
final class ApiBodyLimit {
    static final int MAX_BYTES = 1024 * 1024;

    private ApiBodyLimit() {}

    /** 原样保留请求字节供签名验算；不进行解码、裁剪或重新序列化。 */
    static HttpServletRequest bounded(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!request.getRequestURI().startsWith("/api/")
                || !Set.of("POST", "PUT", "PATCH", "DELETE").contains(request.getMethod()))
            return request;
        String contentType = request.getContentType();
        boolean upload =
                request.getMethod().equals("POST")
                        && (request.getRequestURI().matches("/api/attachments/[a-zA-Z0-9_-]{1,36}")
                        || request.getRequestURI().matches("/api/entities/bills/[a-zA-Z0-9_-]{1,36}/channel-receipts"))
                        && contentType != null
                        && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/form-data");
        if (upload) {
            if (request.getContentLengthLong() > 5L * 1024 * 1024) {
                reject(response, "附件请求不得超过5 MB，单个文件不得超过4 MB");
                return null;
            }
            // 实际multipart正文继续由Servlet容器的4MB文件/5MB请求限制处理，包括分块传输。
            return request;
        }
        if (request.getContentLengthLong() > MAX_BYTES) {
            reject(response, "请求正文不得超过1 MiB，请拆分批次");
            return null;
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            reject(response, "请求正文不得超过1 MiB，请拆分批次");
            return null;
        }
        return new HttpServletRequestWrapper(request) {
            final ByteArrayInputStream input = new ByteArrayInputStream(bytes);
            final ServletInputStream stream =
                    new ServletInputStream() {
                        @Override
                        public int read() {
                            return input.read();
                        }

                        @Override
                        public int read(byte[] buffer, int offset, int length) {
                            return input.read(buffer, offset, length);
                        }

                        @Override
                        public boolean isFinished() {
                            return input.available() == 0;
                        }

                        @Override
                        public boolean isReady() {
                            return true;
                        }

                        @Override
                        public void setReadListener(ReadListener listener) {
                            throw new IllegalStateException("本接口采用同步正文读取");
                        }
                    };

            @Override
            public ServletInputStream getInputStream() {
                return stream;
            }

            @Override
            public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            }

            @Override
            public int getContentLength() {
                return bytes.length;
            }

            @Override
            public long getContentLengthLong() {
                return bytes.length;
            }
        };
    }

    private static void reject(HttpServletResponse response, String message) throws IOException {
        response.setStatus(413);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }
}
