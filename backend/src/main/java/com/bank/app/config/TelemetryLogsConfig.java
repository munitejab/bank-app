package com.bank.app.config;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporter;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.resources.Resource;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;

/**
 * Ships application logs to Grafana Cloud (Loki) over OTLP. Spring Boot 3.3 exports metrics and traces on its
 * own but not logs, so the log pipeline is wired here. Only active when bank.telemetry.enabled=true.
 *
 * Failure-safe by design: logging must never break the app. The exporter is asynchronous (batched, bounded
 * queue); if Grafana is unreachable, records are dropped. It never blocks a request thread.
 */
@Configuration
@ConditionalOnProperty(name = "bank.telemetry.enabled", havingValue = "true")
public class TelemetryLogsConfig {

    private static final Logger log = LoggerFactory.getLogger(TelemetryLogsConfig.class);

    private final SdkLoggerProvider loggerProvider;

    public TelemetryLogsConfig(@Value("${bank.telemetry.endpoint}") String endpoint,
                               @Value("${bank.telemetry.authorization}") String authorization,
                               @Value("${bank.telemetry.environment}") String environment,
                               @Value("${spring.application.name}") String serviceName) {
        Resource resource = Resource.getDefault().merge(Resource.create(Attributes.builder()
                .put(AttributeKey.stringKey("service.name"), serviceName)
                .put(AttributeKey.stringKey("service.instance.id"), UUID.randomUUID().toString())
                .put(AttributeKey.stringKey("deployment.environment"), environment)
                .build()));

        OtlpHttpLogRecordExporter exporter = OtlpHttpLogRecordExporter.builder()
                .setEndpoint(endpoint.replaceAll("/+$", "") + "/v1/logs")
                .addHeader("Authorization", authorization)
                .setTimeout(Duration.ofSeconds(10))
                .build();

        this.loggerProvider = SdkLoggerProvider.builder()
                .setResource(resource)
                .addLogRecordProcessor(BatchLogRecordProcessor.builder(exporter)
                        .setScheduleDelay(Duration.ofSeconds(5))
                        .setMaxQueueSize(2048)
                        .build())
                .build();

        // Hand the SDK to the logback appender declared in logback-spring.xml (it has been buffering until now).
        OpenTelemetryAppender.install(OpenTelemetrySdk.builder().setLoggerProvider(loggerProvider).build());
        log.info("Log export to Grafana Cloud enabled (environment={})", environment);
    }

    /** Flush what is queued so the last lines before a shutdown (often the interesting ones) are not lost. */
    @PreDestroy
    void flush() {
        loggerProvider.shutdown().join(5, TimeUnit.SECONDS);
    }
}
