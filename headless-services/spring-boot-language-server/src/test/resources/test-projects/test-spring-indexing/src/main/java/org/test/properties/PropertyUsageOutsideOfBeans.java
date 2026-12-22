package org.test.properties;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.prepost.PreAuthorize;

public class PropertyUsageOutsideOfBeans {

	@Value("#{'${my.spel.prop:default}' matches 'x' ? environment['my.spel.prop'] : 'y'}")
	private String someProp;

	@Scheduled(cron = "${my.spel.prop}")
	public void scheduled() {
	}

	@PreAuthorize("@environment.getProperty('my.spel.prop') == 'x'")
	public void secured() {
	}

	private record Nested(@Value("${my.spel.prop}") String someProp) {
	}

}
