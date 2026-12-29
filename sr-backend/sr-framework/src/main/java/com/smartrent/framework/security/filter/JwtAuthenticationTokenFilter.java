package com.smartrent.framework.security.filter;

import java.io.IOException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import com.alibaba.fastjson2.JSON;
import com.smartrent.common.constant.HttpStatus;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.common.core.domain.model.LoginUser;
import com.smartrent.common.utils.SecurityUtils;
import com.smartrent.common.utils.StringUtils;
import com.smartrent.framework.web.service.TokenService;

/**
 * token过滤器 验证token有效性
 *
 * @author ruoyi
 */
@Component
public class JwtAuthenticationTokenFilter extends OncePerRequestFilter
{
    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationTokenFilter.class);

    @Autowired
    private TokenService tokenService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException
    {
        LoginUser loginUser;
        try
        {
            loginUser = tokenService.getLoginUser(request);
        }
        catch (DataAccessException e)
        {
            String uri = request.getRequestURI();
            if (isPublicReadOnlyPath(request.getMethod(), uri))
            {
                log.warn("公开只读请求[{}]鉴权阶段 Redis 不可用，按匿名继续放行: {}", uri, e.getMessage());
                chain.doFilter(request, response);
                return;
            }
            log.error("受保护请求[{}]鉴权阶段 Redis 不可用，返回 HTTP 503 避免误触发 401 清退在线用户: {}", uri, e.getMessage());
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType("application/json");
            response.setCharacterEncoding("utf-8");
            response.getWriter().print(JSON.toJSONString(
                    AjaxResult.error(HttpStatus.SERVICE_UNAVAILABLE, "认证缓存服务暂不可用，请稍后重试")));
            return;
        }

        if (StringUtils.isNotNull(loginUser) && StringUtils.isNull(SecurityUtils.getAuthentication()))
        {
            tokenService.verifyToken(loginUser);
            UsernamePasswordAuthenticationToken authenticationToken = new UsernamePasswordAuthenticationToken(
                    loginUser, null, loginUser.getAuthorities());
            authenticationToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authenticationToken);
        }
        chain.doFilter(request, response);
    }

    private boolean isPublicReadOnlyPath(String method, String uri)
    {
        if (uri == null)
        {
            return false;
        }
        if ("GET".equalsIgnoreCase(method)
                && (uri.startsWith("/portal/public/") || "/health".equals(uri) || "/captchaImage".equals(uri)))
        {
            return true;
        }
        return "/login".equals(uri) || "/register".equals(uri);
    }
}
