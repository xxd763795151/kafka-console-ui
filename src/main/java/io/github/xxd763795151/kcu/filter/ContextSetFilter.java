package io.github.xxd763795151.kcu.filter;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.dao.ClusterInfoMapper;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2022-01-05 19:56:25
 **/
@Slf4j
@Component
public class ContextSetFilter implements Filter {

    private Set<String> excludes = new HashSet<>();

    {
        excludes.add("/cluster/info/peek");
        excludes.add("/cluster/info");
        excludes.add("/cluster/info/test");
        excludes.add("/cluster/info/options");
        excludes.add("/cluster/info/select");
        excludes.add("/config/console");
        excludes.add("/op/console/export");
        excludes.add("/op/console/import");
    }

    @Autowired
    private ClusterInfoMapper clusterInfoMapper;

    @Override
    public void doFilter(ServletRequest req, ServletResponse response,
                         FilterChain chain) throws IOException, ServletException {
        try {
            HttpServletRequest request = (HttpServletRequest) req;
            String uri = RequestPathUtil.getPathWithinContext(request);
            if (!excludes.contains(uri)) {
                String headerId = request.getHeader(Header.ID);
                String specificId = request.getHeader(Header.SPECIFIC_ID);
                if (StringUtils.isNotBlank(specificId)) {
                    headerId = specificId;
                }
                if (StringUtils.isBlank(headerId)) {
                    writeFailedResponse(response, "没有集群信息，请先切换集群");
                    return;
                } else {
                    ClusterInfoDO infoDO = clusterInfoMapper.selectById(Long.valueOf(headerId));
                    if (infoDO == null) {
                        writeFailedResponse(response, "该集群找不到信息，请切换一个有效集群");
                        return;
                    }
                    try {
                        ContextConfigHolder.CONTEXT_CONFIG.set(ContextConfig.from(infoDO));
                    } catch (RuntimeException e) {
                        log.warn("集群 {} 的连接属性解析失败，异常类型 {}", infoDO.getId(), e.getClass().getSimpleName());
                        writeFailedResponse(response, "集群连接属性格式错误，请检查集群配置");
                        return;
                    }
                }
            }
            chain.doFilter(req, response);
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }

    private void writeFailedResponse(ServletResponse response, String message) throws IOException {
        ResponseData failed = ResponseData.create().failed(message);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().println(ConvertUtil.toJsonString(failed));
    }

    interface Header {
        String ID = "X-Cluster-Info-Id";
        String NAME = "X-Cluster-Info-Name";
        String SPECIFIC_ID = "X-Specific-Cluster-Info-Id";
    }
}
