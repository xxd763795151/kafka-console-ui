package io.github.xxd763795151.kcu;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * @author 晓东哥哥
 */
@MapperScan("io.github.xxd763795151.kcu.dao")
@SpringBootApplication
@EnableScheduling
public class KafkaConsoleUiApplication {

	public static void main(String[] args) {
		SpringApplication.run(KafkaConsoleUiApplication.class, args);
	}

}
