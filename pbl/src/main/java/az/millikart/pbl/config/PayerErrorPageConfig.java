package az.millikart.pbl.config;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.thymeleaf.ITemplateEngine;

@Configuration
public class PayerErrorPageConfig implements WebMvcConfigurer {

    private final ITemplateEngine templateEngine;

    public PayerErrorPageConfig(ITemplateEngine templateEngine) {
        this.templateEngine = templateEngine;
    }

    // Ставить после Jackson: иначе Postman и тесты получат HTML вместо JSON.
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        converters.add(new PayerErrorPageConverter(templateEngine));
    }
}
