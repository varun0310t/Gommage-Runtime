package io.gommage.api.website;

import java.time.Duration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The website's pages, as the website module builds them. The browser gets the same file at each of
 * these addresses, and the script in it shows the right page. The script's own list is in main.tsx.
 */
@RestController
class PagesController implements WebMvcConfigurer {

    @GetMapping(path = {"/", "/sign-in", "/jobs/{id}", "/keys"}, produces = MediaType.TEXT_HTML_VALUE)
    Resource page() {
        return new ClassPathResource("static/index.html");
    }

    /** The browser need not ask for these again: their names change with what is in them. */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/assets/**")
                .addResourceLocations("classpath:/static/assets/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
    }
}
