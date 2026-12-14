package vn.com.d2s.smr.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;
import vn.com.d2s.smr.service.mt.impl.SignalRMeetingEventPublisher;

import java.util.List;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private static final int MAX_MESSAGE_BUFFER_SIZE = 512 * 1024;

    private final SignalRMeetingEventPublisher signalRPublisher;
    private final HubAuthHandshakeInterceptor authInterceptor;
    private final CorsProperties corsProperties;

    public WebSocketConfig(
            SignalRMeetingEventPublisher signalRPublisher,
            HubAuthHandshakeInterceptor authInterceptor,
            CorsProperties corsProperties
    ) {
        this.signalRPublisher = signalRPublisher;
        this.authInterceptor = authInterceptor;
        this.corsProperties = corsProperties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        List<String> origins = corsProperties != null && corsProperties.allowedOrigins() != null
                ? corsProperties.allowedOrigins().stream().map(String::trim).filter(o -> !o.isEmpty()).toList()
                : List.of();
        String[] allowedPatterns = origins.isEmpty() ? new String[]{"*"} : origins.toArray(String[]::new);

        registry.addHandler(signalRPublisher, "/meetinghub")
                .addInterceptors(authInterceptor)
                .setAllowedOriginPatterns(allowedPatterns);
    }

    @Bean
    public ServletServerContainerFactoryBean createWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(MAX_MESSAGE_BUFFER_SIZE);
        container.setMaxBinaryMessageBufferSize(MAX_MESSAGE_BUFFER_SIZE);
        return container;
    }
}
