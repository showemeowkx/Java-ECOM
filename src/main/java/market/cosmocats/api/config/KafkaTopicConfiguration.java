package market.cosmocats.api.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfiguration {

    @Bean
    public NewTopic orderPlacedTopic(@Value("${cosmocats.kafka.topics.order-placed}") String name,
                                     @Value("${cosmocats.kafka.topics.order-placed-partitions}") int partitions) {
        return TopicBuilder.name(name)
                .partitions(partitions)
                .replicas(1)
                .build();
    }

    /** Dead-letter topic; same partition count because failed records keep their partition. */
    @Bean
    public NewTopic orderPlacedDeadLetterTopic(@Value("${cosmocats.kafka.topics.order-placed}") String name,
                                               @Value("${cosmocats.kafka.topics.order-placed-partitions}") int partitions) {
        return TopicBuilder.name(name + ".DLT")
                .partitions(partitions)
                .replicas(1)
                .build();
    }
}
