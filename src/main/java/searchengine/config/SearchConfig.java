package searchengine.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "search")
public class SearchConfig {

    private double maxLemmaPercent = 0.8;

    public double getMaxLemmaPercent() {
        return maxLemmaPercent;
    }

    public void setMaxLemmaPercent(double maxLemmaPercent) {
        this.maxLemmaPercent = maxLemmaPercent;
    }
}
