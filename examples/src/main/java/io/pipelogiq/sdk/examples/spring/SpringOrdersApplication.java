package io.pipelogiq.sdk.examples.spring;

import io.pipelogiq.sdk.examples.RecordOrder;
import io.pipelogiq.sdk.examples.ValidateOrder;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

/** The starter loads application.yml and owns the worker as a Spring lifecycle bean. */
@SpringBootApplication
@Import({ValidateOrder.class, RecordOrder.class})
public class SpringOrdersApplication {
  public static void main(String[] args) {
    SpringApplication.run(SpringOrdersApplication.class, args);
  }
}
