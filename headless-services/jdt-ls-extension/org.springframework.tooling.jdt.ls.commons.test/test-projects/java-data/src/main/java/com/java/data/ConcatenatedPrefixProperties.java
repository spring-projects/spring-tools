package com.java.data;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = ExampleProperties.PREFIX + ".concatenated", ignoreUnknownFields = false)
public class ConcatenatedPrefixProperties {

    private String name;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

}
