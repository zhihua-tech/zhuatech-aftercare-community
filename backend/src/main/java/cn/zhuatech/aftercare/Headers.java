package cn.zhuatech.aftercare;

import jakarta.servlet.*;
import jakarta.servlet.http.*;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 同源部署及浏览器安全头。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Component
public class Headers extends OncePerRequestFilter {
    private final PublicAuthThrottle authThrottle;

    public Headers(PublicAuthThrottle authThrottle) {
        this.authThrottle = authThrottle;
    }

    @org.springframework.beans.factory.annotation.Value("${WECHAT_WEB_ENABLED:false}")
    private boolean wechatWeb;

    @Override
    protected void doFilterInternal(
            HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader(
                "Content-Security-Policy",
                "default-src 'self'; script-src 'self'"
                        + (wechatWeb ? " https://res.wx.qq.com" : "")
                        + "; style-src 'self' 'unsafe-inline'; img-src"
                        + " 'self' data: blob:; font-src 'self' data:; connect-src 'self';"
                        + " frame-ancestors 'none'; base-uri 'self'; object-src 'none'");
        if (req.getServletPath().startsWith("/api/")
                || req.getRequestURI().startsWith("/api/")
                || req.getParameter("wechat_binding") != null) {
            res.setHeader("Cache-Control", "no-store");
        }
        if (!authThrottle.allow(req, res)) return;
        HttpServletRequest bounded = ApiBodyLimit.bounded(req, res);
        if (bounded != null) chain.doFilter(bounded, res);
    }
}
