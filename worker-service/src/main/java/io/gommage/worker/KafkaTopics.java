package io.gommage.worker;

import io.gommage.common.messaging.Topics;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Declared here as well as in the API, so a worker can start before the API. */
@Configuration(proxyBeanMethods = false)
class KafkaTopics {

    @Bean
    NewTopic jobsTopic() {
        return TopicBuilder.name(Topics.JOBS).partitions(Topics.JOBS_PARTITIONS).replicas(1).build();
    }

    @Bean
    NewTopic jobControlTopic() {
        return TopicBuilder.name(Topics.JOB_CONTROL).partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic jobOutputTopic() {
        return TopicBuilder.name(Topics.JOB_OUTPUT)
                .partitions(Topics.JOB_OUTPUT_PARTITIONS)
                .replicas(1)
                .config(TopicConfig.RETENTION_MS_CONFIG, Topics.JOB_OUTPUT_RETENTION_MS)
                .build();
    }
}
