package com.smartrent.framework.web.exception;

import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.PoolException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingPathVariableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import com.smartrent.common.constant.HttpStatus;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.common.core.text.Convert;
import com.smartrent.common.exception.DemoModeException;
import com.smartrent.common.exception.ServiceException;
import com.smartrent.common.utils.StringUtils;
import com.smartrent.common.utils.html.EscapeUtil;

/**
 * 全局异常处理器（对外响应统一脱敏，根因明细仅记录服务端日志）
 *
 * @author ruoyi
 */
@RestControllerAdvice
public class GlobalExceptionHandler
{
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String REDIS_UNAVAILABLE_MSG = "缓存服务暂不可用，请稍后重试或联系管理员检查 Redis 服务";

    private String sanitizeForLog(String raw)
    {
        if (raw == null)
        {
            return "";
        }
        return raw.replace("\r", "").replace("\n", "");
    }

    /**
     * 权限校验异常
     */
    @ExceptionHandler(AccessDeniedException.class)
    public AjaxResult handleAccessDeniedException(AccessDeniedException e, HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        log.error("请求地址'{}',权限校验失败'{}'", requestURI, e.getMessage());
        return AjaxResult.error(HttpStatus.FORBIDDEN, "没有权限，请联系管理员授权");
    }

    /**
     * 请求方式不支持
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public AjaxResult handleHttpRequestMethodNotSupported(HttpRequestMethodNotSupportedException e,
            HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        log.error("请求地址'{}',不支持'{}'请求", requestURI, e.getMethod());
        return AjaxResult.error(HttpStatus.BAD_METHOD, "不支持该请求方式");
    }

    /**
     * 业务异常
     */
    @ExceptionHandler(ServiceException.class)
    public AjaxResult handleServiceException(ServiceException e, HttpServletRequest request)
    {
        log.error(e.getMessage(), e);
        Integer code = e.getCode();
        String msg = StringUtils.isNotEmpty(e.getMessage()) ? e.getMessage() : "业务处理失败";
        return StringUtils.isNotNull(code) ? AjaxResult.error(code, msg) : AjaxResult.error(msg);
    }

    /**
     * 请求路径中缺少必需的路径变量
     */
    @ExceptionHandler(MissingPathVariableException.class)
    public AjaxResult handleMissingPathVariableException(MissingPathVariableException e, HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        log.error("请求路径中缺少必需的路径变量'{}',发生系统异常.", requestURI, e);
        return AjaxResult.error(HttpStatus.BAD_REQUEST, String.format("请求路径中缺少必需的路径变量[%s]", e.getVariableName()));
    }

    /**
     * 请求参数类型不匹配
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public AjaxResult handleMethodArgumentTypeMismatchException(MethodArgumentTypeMismatchException e, HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        String value = Convert.toStr(e.getValue());
        if (StringUtils.isNotEmpty(value))
        {
            value = EscapeUtil.clean(value);
        }
        Class<?> requiredType = e.getRequiredType();
        String expectedType = requiredType != null ? requiredType.getSimpleName() : "期望类型";
        log.error("请求参数类型不匹配'{}',参数[{}],期望类型[{}],输入值[{}]", requestURI, e.getName(), expectedType, value, e);
        return AjaxResult.error(HttpStatus.BAD_REQUEST, String.format("请求参数[%s]格式不正确", e.getName()));
    }

    /**
     * Redis 连接异常
     */
    @ExceptionHandler(RedisConnectionFailureException.class)
    public AjaxResult handleRedisConnectionFailureException(RedisConnectionFailureException e, HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        log.error("请求地址'{}',Redis 连接异常: {}", requestURI, e.getMessage(), e);
        return AjaxResult.error(HttpStatus.ERROR, REDIS_UNAVAILABLE_MSG);
    }

    /**
     * Redis 超时、连接池耗尽与底层系统异常
     */
    @ExceptionHandler({ QueryTimeoutException.class, PoolException.class, RedisSystemException.class })
    public AjaxResult handleRedisAccessException(Exception e, HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        log.error("请求地址'{}',Redis 访问异常({}): {}", requestURI, e.getClass().getSimpleName(), e.getMessage(), e);
        return AjaxResult.error(HttpStatus.ERROR, REDIS_UNAVAILABLE_MSG);
    }

    /**
     * 拦截未知的运行时异常（统一脱敏，禁止向客户端透传原始内部异常或 SQL/连接信息）
     */
    @ExceptionHandler(RuntimeException.class)
    public AjaxResult handleRuntimeException(RuntimeException e, HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        log.error("请求地址'{}',发生未知异常.", requestURI, e);
        return AjaxResult.error("系统处理异常，请稍后重试");
    }

    /**
     * 系统异常（统一脱敏，禁止向客户端透传原始内部异常或堆栈信息）
     */
    @ExceptionHandler(Exception.class)
    public AjaxResult handleException(Exception e, HttpServletRequest request)
    {
        String requestURI = sanitizeForLog(request != null ? request.getRequestURI() : "");
        log.error("请求地址'{}',发生系统异常.", requestURI, e);
        return AjaxResult.error("系统繁忙，请稍后重试");
    }

    /**
     * 自定义验证异常
     */
    @ExceptionHandler(BindException.class)
    public AjaxResult handleBindException(BindException e)
    {
        log.error(e.getMessage(), e);
        List<ObjectError> errors = e.getAllErrors();
        String message = (errors != null && !errors.isEmpty() && StringUtils.isNotEmpty(errors.get(0).getDefaultMessage()))
                ? errors.get(0).getDefaultMessage()
                : "请求参数校验失败";
        return AjaxResult.error(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * 自定义验证异常
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Object handleMethodArgumentNotValidException(MethodArgumentNotValidException e)
    {
        log.error(e.getMessage(), e);
        FieldError fieldError = e.getBindingResult().getFieldError();
        String message = (fieldError != null && StringUtils.isNotEmpty(fieldError.getDefaultMessage()))
                ? fieldError.getDefaultMessage()
                : "请求参数校验失败";
        return AjaxResult.error(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * 演示模式异常
     */
    @ExceptionHandler(DemoModeException.class)
    public AjaxResult handleDemoModeException(DemoModeException e)
    {
        return AjaxResult.error("演示模式，不允许操作");
    }
}
