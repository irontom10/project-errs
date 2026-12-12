package net.errs.common.web;

import net.errs.common.security.PermissionInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** MVC registration: permission enforcement for authenticated users. */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final PermissionInterceptor permissionInterceptor;

    private final NavigationPrefetch navigationPrefetch;

    public WebConfig(PermissionInterceptor permissionInterceptor,
                     NavigationPrefetch navigationPrefetch) {
        this.permissionInterceptor = permissionInterceptor;
        this.navigationPrefetch = navigationPrefetch;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(permissionInterceptor).addPathPatterns("/**").order(0);
        registry.addInterceptor(navigationPrefetch).addPathPatterns("/**").order(1);
    }
}