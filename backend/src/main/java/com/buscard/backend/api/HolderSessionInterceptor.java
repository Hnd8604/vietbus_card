package com.buscard.backend.api;

import com.buscard.backend.service.ApiException;
import com.buscard.backend.service.CardAuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Kiosks reach a passenger or a card's history only with that holder's session. Checked before the request body is
 * read, so a kiosk without a session always gets 403.
 */
@Configuration
public class HolderSessionInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    private final CardAuthService cardAuth;

    public HolderSessionInterceptor(CardAuthService cardAuth) {
        this.cardAuth = cardAuth;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/passengers/*", "/api/passengers/*/photo",
                "/api/transactions/card/*");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        @SuppressWarnings("unchecked")
        Map<String, String> vars = (Map<String, String>) request.getAttribute(
                HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (vars == null) {
            return true;
        }
        if (vars.containsKey("cardId")) {
            cardAuth.requireCard(vars.get("cardId"));
        } else if (vars.containsKey("id")) {
            try {
                cardAuth.requirePassenger(Long.parseLong(vars.get("id")));
            } catch (NumberFormatException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "id: giá trị không hợp lệ");
            }
        }
        return true;
    }
}
