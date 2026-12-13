package dev.agner.portfolio.usecase

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.opentelemetry.api.metrics.Meter
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.metrics.data.MetricData
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import org.slf4j.LoggerFactory

/**
 * The shared telemetry test harness: one OTel SDK feeding an in-memory metric reader, plus a
 * helper that captures a logger's structured records through a Logback `ListAppender`. A signal
 * slice builds it beside its service, asserts through [meter] and the captured events, then
 * [close]s it — always the real API, never the Spring singleton.
 */
class TelemetryFixture : AutoCloseable {

    private val reader = InMemoryMetricReader.create()
    private val sdk = OpenTelemetrySdk.builder()
        .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(reader).build())
        .build()
    private val appenders = mutableListOf<Pair<Logger, ListAppender<ILoggingEvent>>>()

    val meter: Meter = sdk.meterBuilder("test-service").build()

    fun metrics(): Collection<MetricData> = reader.collectAllMetrics()

    fun metric(name: String): MetricData = metrics().single { it.name == name }

    /** Resolves [name]'s Logback logger and captures its records; the pair is logger to appender. */
    fun capture(name: String): Pair<Logger, ListAppender<ILoggingEvent>> {
        val log = (LoggerFactory.getILoggerFactory() as LoggerContext).getLogger(name)
        return log to capture(log)
    }

    /** Captures [log]'s records until [close]; the returned appender holds the live list. */
    fun capture(log: Logger): ListAppender<ILoggingEvent> {
        val appender = ListAppender<ILoggingEvent>()
        appender.context = log.loggerContext
        appender.start()
        log.addAppender(appender)
        appenders += log to appender
        return appender
    }

    override fun close() {
        for ((log, appender) in appenders) {
            log.detachAppender(appender)
            appender.stop()
        }
        appenders.clear()
        sdk.close()
    }
}
