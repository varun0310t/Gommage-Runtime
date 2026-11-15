package io.gommage.api.messaging;

import io.gommage.common.messaging.Topics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * The topics this service writes to. Spring creates them on startup if they do not exist yet.
 * One replica, because local development and the tests run a single broker.
 */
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
}
