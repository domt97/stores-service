package com.dotran.oms.store;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

// UserDetailsServiceAutoConfiguration excluded: the token chains (SecurityConfig) do not make it back off, and it would
// log a generated password (oms-core README, Security).
@SpringBootApplication(scanBasePackages = "com.dotran.oms", exclude = UserDetailsServiceAutoConfiguration.class)
public class StoreApplication {

	public static void main(String[] args) {
		SpringApplication.run(StoreApplication.class, args);
	}

}
